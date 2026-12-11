package controllers

import com.gu.ai.x.play.json.Encoders._
import software.amazon.awssdk.services.sfn.model.{
  ExecutionAlreadyExistsException,
  ExecutionListItem
}
import com.gu.media.MediaAtomMakerPermissionsProvider
import com.gu.media.logging.Logging
import com.gu.media.model.{
  ClientAsset,
  ClientAssetProcessing,
  MediaAtom,
  MediaAtomPublishSettings,
  VideoSource,
  YouTubeAsset
}
import com.gu.media.upload.model._
import com.gu.media.util.{MediaAtomHelpers, MediaAtomImplicits}
import com.gu.media.youtube.YouTubeVideos
import com.gu.pandahmac.HMACAuthActions
import data.{DataStores, UnpackedDataStores}
import com.gu.ai.x.play.json.Jsonx
import com.gu.media.telemetry.{TagLong, TagString, Telemetry}
import model.commands.CommandExceptions.{
  AssetVersionClaimFailed,
  commandExceptionAsResult
}
import model.commands.{SubtitleFileDeleteCommand, SubtitleFileUploadCommand}
import org.scanamo.{ConditionNotMet, Table}
import org.scanamo.generic.auto._
import org.scanamo.syntax._
import play.api.libs.Files
import play.api.libs.json.{Format, Json}
import play.api.mvc.{
  Action,
  AnyContent,
  ControllerComponents,
  MultipartFormData,
  Result
}
import util._

import scala.annotation.tailrec
import scala.util.control.NonFatal

class UploadController(
    override val authActions: HMACAuthActions,
    awsConfig: AWSConfig,
    stepFunctions: StepFunctions,
    override val stores: DataStores,
    override val permissions: MediaAtomMakerPermissionsProvider,
    youTube: YouTubeVideos,
    telemetry: Telemetry,
    override val controllerComponents: ControllerComponents
) extends AtomController
    with Logging
    with JsonRequestParsing
    with UnpackedDataStores
    with MediaAtomImplicits {

  import authActions.APIAuthAction

  private val credsGenerator = new CredentialsGenerator(awsConfig)
  private val uploadDecorator = new UploadDecorator(awsConfig, stepFunctions)
  private val assetVersionManager =
    new AssetVersionManager(awsConfig, AssetClaimSource.UploadPipeline)

  /** prepares a list of ClientAssets that represent the multiple versioned
    * assets for the atom to be displayed in the client. The list is made up of
    * existing assets in the atom (atomAssets) plus assets derived from any
    * state machine upload jobs that are currently running (jobAssets). If an
    * upload is running for an existing asset, then the asset info is merged
    * into the job asset so that the job progress can be seen in the client.
    * Finally, the two sets of assets are deduplicated, so there is one asset
    * per version and sorted so that newest assets are first.
    * @param atomId
    * @return
    */
  def list(atomId: String): Action[AnyContent] = APIAuthAction { req =>
    try {
      val clientAssets = clientAssetsForAtom(atomId)
      Ok(Json.toJson(clientAssets))
    } catch {
      commandExceptionAsResult
    }
  }

  private[controllers] def clientAssetsForAtom(
      atomId: String
  ): List[ClientAsset] = {
    val atom = MediaAtom.fromThrift(
      getPreviewAtom(atomId),
      MediaAtomPublishSettings(atomId)
    )
    val withStatus = ClientAsset.fromAssets(atom.assets).map(addYouTubeStatus)
    val atomAssets = withStatus.map { asset =>
      uploadDecorator.addMetadata(atom.id, asset)
    }

    val jobs = stepFunctions.getJobs(atomId)
    val jobAssets = jobs.flatMap(jobAsAsset)

    // merge existing assets with running/failed jobs
    val mergedJobAssets = jobAssets.map(getRunning(atomAssets, _))

    // if multiple jobs for same asset version, only keep the latest
    val assetsByVersion = (atomAssets ++ mergedJobAssets).groupBy(_.id)
    val latestAssets = assetsByVersion.map { case (_, job) =>
      job.maxBy(startTime)
    }.toList

    // sort newest asset version first
    latestAssets.sortBy(ClientAsset.getVersion).reverse
  }

  def create: Action[AnyContent] = APIAuthAction { implicit raw =>
    parse(raw) { req: UploadRequest =>
      if (req.size <= 0 || req.size > Upload.MaxUploadSizeBytes) {
        BadRequest(
          s"Upload size must be between 1 and ${Upload.MaxUploadSizeBytes} bytes"
        )
      } else {
        log.info(
          s"Request for upload under atom ${req.atomId}. filename=${req.filename}. size=${req.size}, selfHosted=${req.selfHost}"
        )
        telemetry.sendTelemetryEvent(
          "VIDEO_CREATED",
          Map(
            "atomId" -> TagString(req.atomId),
            "videoSize" -> TagLong(req.size),
            "uploadedBy" -> TagString("MAM")
          )
        )
        val thriftAtom = getPreviewAtom(req.atomId)
        val atom =
          MediaAtom.fromThrift(thriftAtom, MediaAtomPublishSettings(req.atomId))

        val userEmail = raw.user.email

        val assetVersion = assetVersionManager.claimThisOrNextAvailableVersion(
          atomId = atom.id,
          version = MediaAtomHelpers.getNextAssetVersion(thriftAtom.tdata),
          userEmail = userEmail,
          originalFilename = Some(req.filename)
        ) match {
          case Right(claimedVersion) => claimedVersion
          case Left(error) =>
            log.error(error.message)
            AssetVersionClaimFailed(error.message)
        }

        val upload = start(atom, userEmail, req, assetVersion)

        log.info(
          s"Upload created under atom ${req.atomId}. upload=${upload.id}. parts=${upload.parts.size}, selfHosted=${upload.metadata.selfHost}"
        )
        Ok(Json.toJson(upload))
      }
    }
  }

  def credentials(id: String, key: String): Action[AnyContent] =
    LookupPermissions { implicit req =>
      getPart(id, key) match {
        case Some(part) =>
          val credentials = credsGenerator.forKey(part.key)
          Ok(Json.toJson(credentials))

        case None =>
          NotFound
      }
    }

  def uploadSubtitleFile(
      atomId: String,
      assetVersion: Int
  ): Action[MultipartFormData[Files.TemporaryFile]] =
    LookupPermissions(parse.multipartFormData) { implicit req =>
      log.info(
        s"Request to upload subtitle file under atom=$atomId assetVersion=$assetVersion"
      )
      val result = for {
        file <- req.body.file("subtitle-file")
        upload <- uploadDecorator.getUpload(s"$atomId-$assetVersion")
      } yield try {
        val subtitleSource = SubtitleFileUploadCommand(
          upload,
          file,
          stores,
          req.user,
          awsConfig
        ).process()

        // add subtitle file to upload asset's list of sources
        val rerunUpload =
          UploadBuilder.buildForSubtitleChange(upload, Some(subtitleSource))

        // reprocessing will also save the upload to the DB, but saving it here first improves UI responsiveness
        saveUploadToDb(rerunUpload)

        processSubtitleChange(rerunUpload)

        log.info(
          s"Upload being reprocessed after subtitle upload ${upload.id}"
        )
        Ok(Json.toJson(rerunUpload))
      } catch {
        commandExceptionAsResult
      }

      result.getOrElse(
        BadRequest
      )
    }

  def deleteSubtitleFile(
      atomId: String,
      assetVersion: Int
  ): Action[AnyContent] =
    LookupPermissions { implicit req =>
      log.info(
        s"Request to delete subtitle file under atom=$atomId assetVersion=$assetVersion"
      )
      uploadDecorator.getUpload(s"$atomId-$assetVersion") match {
        case Some(upload) =>
          try {
            SubtitleFileDeleteCommand(
              upload,
              stores,
              req.user,
              awsConfig
            ).process()

            // remove subtitle files from upload asset's list of sources
            val rerunUpload =
              UploadBuilder.buildForSubtitleChange(upload, None)

            // reprocessing will also save the upload to the DB, but saving it here first improves UI responsiveness
            saveUploadToDb(rerunUpload)

            processSubtitleChange(rerunUpload)

            log.info(
              s"Upload being reprocessed after subtitle deletion ${upload.id}"
            )
            Ok(Json.toJson(rerunUpload))
          } catch {
            commandExceptionAsResult
          }
        case _ =>
          NotFound
      }
    }

  @tailrec
  private def start(
      atom: MediaAtom,
      email: String,
      req: UploadRequest,
      assetVersion: Long
  ): Upload = try {
    val upload = UploadBuilder.build(atom, email, assetVersion, req, awsConfig)
    stepFunctions.start(upload)

    upload
  } catch {
    /** @todo
      *   once the new asset version claim mechanism has been live long enough
      *   for any existing executions to have been flushed through, we should be
      *   able to remove this path, and then `start()` will no longer need to be
      *   recursive.
      */
    case _: ExecutionAlreadyExistsException => {
      log.warn(
        s"Execution already exists for atom ${atom.id} version ${assetVersion}. Trying next available version from claims table."
      )
      val nextVersion = assetVersionManager
        .claimThisOrNextAvailableVersion(
          atom.id,
          assetVersion,
          userEmail = email,
          originalFilename = Some(req.filename)
        )
        .fold(
          error => {
            log.error(error.message)
            AssetVersionClaimFailed(error.message)
          },
          identity
        )
      start(atom, email, req, nextVersion)
    }
  }

  /** re-run an existing upload through the state machine to reprocess the video
    * after subtitle changes
    * @param upload
    * @return
    */
  private def processSubtitleChange(upload: Upload): Unit = {
    val executionName =
      s"${upload.id}.${Upload.getCurrentSubtitleVersion(upload)}"
    stepFunctions.start(upload, Some(executionName))
  }

  private def addYouTubeStatus(video: ClientAsset): ClientAsset =
    video.asset match {
      case Some(YouTubeAsset(id)) =>
        try {
          val status =
            youTube.getProcessingStatus(id).map(ClientAssetProcessing(_))
          video.copy(processing = status)
        } catch {
          case NonFatal(e) =>
            log.error(s"Unable to get YouTube status for ${video.id}", e)
            video
        }

      case _ =>
        video
    }

  private def getPart(id: String, key: String): Option[UploadPart] = for {
    upload <- stepFunctions.getById(id)
    part <- upload.parts.find(_.key == key)
  } yield part

  private def jobAsAsset(job: ExecutionListItem): Option[ClientAsset] = {
    val events = stepFunctions.getEventsInReverseOrder(job)
    val startTimestamp = job.startDate().toEpochMilli

    val upload = stepFunctions.getTaskEntered(events)
    val error = stepFunctions.getExecutionFailed(events)

    upload.map { case (state, upload) =>
      val assetVersion = upload.id.split("-").last
      ClientAsset
        .fromUpload(state, startTimestamp, upload, error)
        .copy(id = assetVersion)
    }
  }

  private def getRunning(
      atomAssets: List[ClientAsset],
      jobAsset: ClientAsset
  ): ClientAsset = {
    val existingAsset = atomAssets.find(_.id == jobAsset.id)

    existingAsset match {
      case Some(asset) =>
        // merge job's processing info with existing asset
        jobAsset.copy(asset = asset.asset)
      case None =>
        // return the running job as an asset
        jobAsset
    }
  }

  private def startTime(asset: ClientAsset): Long =
    asset.metadata.map(_.startTimestamp).getOrElse(0)

  private def saveUploadToDb(upload: Upload): Unit = {
    val table = Table[Upload](awsConfig.cacheTableName)
    awsConfig.scanamo.exec(table.put(upload))
  }
}

object UploadController {
  case class CreateResponse(
      id: String,
      region: String,
      bucket: String,
      parts: List[UploadPart]
  )
  implicit val createResponseFormat: Format[CreateResponse] =
    Jsonx.formatCaseClass[CreateResponse]
}
