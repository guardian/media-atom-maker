import software.amazon.awssdk.auth.credentials.{
  AwsCredentialsProvider,
  AwsCredentialsProviderChain,
  InstanceProfileCredentialsProvider,
  ProfileCredentialsProvider
}
import com.google.api.client.googleapis.auth.oauth2.GoogleCredential
import com.gu.atom.play.ReindexController
import com.gu.media.aws.{AwsCredentials, S3Access, SecretsManagerAccess}
import com.gu.media.config.{Code, Stage}
import com.gu.media.telemetry.{Telemetry, HMACClient}
import com.gu.media.{Capi, MediaAtomMakerPermissionsProvider, Settings}
import com.gu.media.iconik.{
  DynamoIconikAtomStore,
  IconikApiClient,
  IconikCredentials,
  IconikSyncService,
  IconikValidationService
}
import com.gu.pandomainauth.{PanDomainAuthSettingsRefresher, S3BucketLoader}
import controllers._
import data._
import org.apache.pekko.actor.ActorSystem
import play.api.ApplicationLoader.Context
import play.api.{
  Application,
  ApplicationLoader,
  BuiltInComponentsFromContext,
  Configuration,
  Logger,
  LoggerConfigurator,
  Mode,
  OptionalSourceMapper
}
import play.api.libs.ws.WSClient
import play.api.libs.ws.ahc.AhcWSComponents
import play.api.mvc.{ControllerComponents, EssentialFilter}
import play.filters.HttpFiltersComponents
import router.Routes
import schedule.GridAPI
import util._

import java.io.FileInputStream
import java.net.http.HttpClient
import java.time.Duration
import scala.concurrent.Future
import scala.util.{Failure, Success, Try}

class MediaAtomMakerLoader extends ApplicationLoader {
  override def load(context: Context): Application = new MediaAtomMaker(
    context
  ).application
}

class MediaAtomMaker(context: Context)
    extends BuiltInComponentsFromContext(context)
    with AhcWSComponents
    with AssetsComponents
    with HttpFiltersComponents {

  // required to start logging (https://www.playframework.com/documentation/2.5.x/ScalaCompileTimeDependencyInjection)
  LoggerConfigurator(context.environment.classLoader)
    .foreach(_.configure(context.environment))

  // Constructed eagerly: initialising the Sentry SDK must happen before anything
  // that might capture an event.
  val sentryConfig = new SentryConfig(configuration)

  override lazy val httpFilters: Seq[EssentialFilter] =
    Seq(
      new SentryTracingFilter(sentryConfig)(executionContext),
      new RequestLoggingFilter()(materializer, executionContext)
    ) ++ super.httpFilters.filterNot(_ == allowedHostsFilter)

  override lazy val httpErrorHandler = new RequestLogging(
    environment,
    configuration,
    new OptionalSourceMapper(devContext.map(_.sourceMapper)),
    () => router,
    sentryConfig
  )

  private val config = configuration.underlying

  private val credentials = environment.mode match {
    case Mode.Dev => AwsCredentials.dev(Settings(config))
    case _        => AwsCredentials.app(Settings(config))
  }
  val profileName =
    configuration
      .getOptional[String]("panda.awsCredsProfile")
      .getOrElse("panda")

  val pandaAwsCredentialsProvider: AwsCredentialsProvider =
    AwsCredentialsProviderChain
      .builder()
      .addCredentialsProvider(
        AwsCredentialsProviderChain.of(
          ProfileCredentialsProvider.create(profileName),
          InstanceProfileCredentialsProvider.create()
        )
      )
      .build()

  private lazy val domain = configuration.get[String]("panda.domain")

  val panDomainSettings = PanDomainAuthSettingsRefresher(
    domain = domain,
    system = "video",
    S3BucketLoader.forAwsSdkV2(
      S3Access.buildClient(pandaAwsCredentialsProvider, "eu-west-1"),
      configuration
        .getOptional[String]("panda.bucketName")
        .getOrElse("pan-domain-auth-settings")
    )
  )

  private val aws = new AWSConfig(config, credentials)
  private val iconikDynamoDbAsyncClient = aws.dynamoDbAsyncSdkV2
  applicationLifecycle.addStopHook { () =>
    iconikDynamoDbAsyncClient.close()
    Future.successful(())
  }

  private val permissionsStage = aws.stage match {
    case "PROD" => "PROD"
    case _      => "CODE"
  }

  private val permissions = new MediaAtomMakerPermissionsProvider(
    permissionsStage,
    aws.awsV2Region.id(),
    aws.credentials.instance.awsV2Creds
  )

  private val hmacAuthActions = new PanDomainAuthActions {
    override def conf: Configuration = MediaAtomMaker.this.configuration

    override def wsClient: WSClient = MediaAtomMaker.this.wsClient

    override def controllerComponents: ControllerComponents =
      MediaAtomMaker.this.controllerComponents

    override val panDomainSettings: PanDomainAuthSettingsRefresher =
      MediaAtomMaker.this.panDomainSettings

    override val permissionsProvider = permissions
  }

  private val capi = new Capi(config)

  private val stores = new DataStores(aws, capi)
  private val iconikCredentials = Try(loadIconikCredentials()) match {
    case Success(credentials) => credentials
    // Developer Janus roles may not be able to read the Iconik secret; don't
    // block the whole app from booting locally. Iconik calls will fail instead.
    case Failure(error) if aws.isDev =>
      Logger(getClass).warn(
        "Could not load Iconik credentials in DEV; Iconik API calls will fail",
        error
      )
      IconikCredentials(appId = "", token = "")
    case Failure(error) => throw error
  }

  private def loadIconikCredentials(): IconikCredentials = {
    val secretArn = aws
      .getString("aws.secretsmanager.iconikCredentials")
      .getOrElse(
        throw new IllegalStateException(
          "aws.secretsmanager.iconikCredentials must contain the Secrets Manager ARN"
        )
      )
    val secretValue = aws.getSecret(secretArn) match {
      case Success(value) if value != null && value.nonEmpty => value
      case Success(_) =>
        throw new IllegalStateException("Iconik credentials secret is empty")
      case Failure(error) =>
        throw new IllegalStateException(
          "Failed to retrieve Iconik credentials from Secrets Manager",
          error
        )
    }

    IconikCredentials.fromSecret(secretValue)
  }
  private val iconikApiClient = new IconikApiClient(wsClient)(
    controllerComponents.executionContext
  )
  private val iconikValidationService = new IconikValidationService(
    stores.iconikDataStore,
    iconikApiClient,
    iconikCredentials
  )(controllerComponents.executionContext)
  private val iconikAtomStore = new DynamoIconikAtomStore(
    iconikDynamoDbAsyncClient,
    aws.dynamoTableName,
    aws.publishedDynamoTableName
  )(controllerComponents.executionContext)
  private val iconikSyncService = new IconikSyncService(
    stores.iconikDataStore,
    iconikAtomStore,
    iconikApiClient,
    iconikCredentials
  )(controllerComponents.executionContext)

  private val reindexer = buildReindexer()
  private lazy val gridApiUrl = configuration.get[String]("grid.api")

  private val gridApiScheduler = new GridAPI(
    ActorSystem.create("gridApiScheduler"),
    MediaAtomMaker.this.wsClient,
    gridApiUrl
  )

  private def serviceAccountCertPath = aws.stage match {
    case "PROD" | "CODE" => "/etc/gu/youtube-service-account.json"
    case _ =>
      System.getProperty("user.home") + "/.gu/youtube-service-account.json"
  }

  private val youtubeCredentials: GoogleCredential = GoogleCredential
    .fromStream(new FileInputStream(serviceAccountCertPath))

  private val youTube = YouTube(config, Duration.ofDays(1), youtubeCredentials)

  private val thumbnailGenerator = ThumbnailGenerator(
    environment.getFile("conf/")
  )
  val httpClient = HttpClient.newHttpClient()
  val secretArn = configuration.get[String]("aws.secretsmanager.hmacSecret")
  val stage = Stage(Settings(config).getMandatoryString("stage"))
  lazy val secret: String =
    aws.getSecret(secretArn) getOrElse (throw new Exception(
      s"Could not retrieve $secretArn from secrets manager"
    ))
  val hmacClient = new HMACClient(secret)
  private val telemetry = new Telemetry(stage, hmacClient, httpClient)

  private val api = new Api(
    stores,
    configuration,
    hmacAuthActions,
    youTube,
    aws,
    permissions,
    capi,
    thumbnailGenerator,
    gridApiScheduler,
    telemetry,
    controllerComponents
  )

  private val stepFunctions = new StepFunctions(aws)
  private val uploads = new UploadController(
    hmacAuthActions,
    aws,
    stepFunctions,
    stores,
    permissions,
    youTube,
    telemetry,
    controllerComponents
  )

  private val support = new Support(hmacAuthActions, capi, controllerComponents)
  private val youTubeController =
    new Youtube(hmacAuthActions, youTube, permissions, controllerComponents)

  private val plutoController = new PlutoController(
    config,
    aws,
    hmacAuthActions,
    stores,
    controllerComponents
  )

  private val iconikFileUploader = new IconikFileUploader(
    aws,
    stepFunctions,
    iconikApiClient,
    iconikCredentials
  )

  private val iconikThumbnailUploader = new IconikThumbnailUploader(
    aws,
    stores,
    new S3ImageUtil(aws)
  )

  private val iconikController = new IconikController(
    config,
    aws,
    hmacAuthActions,
    stores,
    iconikSyncService,
    iconikApiClient,
    iconikApiClient,
    iconikCredentials,
    iconikFileUploader,
    iconikThumbnailUploader,
    controllerComponents
  )
  private val iconikValidationController = new IconikValidationController(
    hmacAuthActions,
    iconikValidationService,
    controllerComponents
  )

  private val videoApp = new VideoUIApp(
    hmacAuthActions,
    configuration,
    aws,
    permissions,
    youTube,
    controllerComponents,
    sentryConfig
  )

  private val login = new Login(hmacAuthActions, controllerComponents)
  private val healthcheck = new Healthcheck(aws, controllerComponents)
  override lazy val assets = new Assets(httpErrorHandler, assetsMetadata)

  override val router = new Routes(
    httpErrorHandler,
    api,
    plutoController,
    iconikController,
    iconikValidationController,
    uploads,
    youTubeController,
    reindexer,
    videoApp,
    support,
    login,
    healthcheck,
    assets
  )

  private def buildReindexer() = {
    // pass the parameters manually since the reindexer is part of the atom-maker lib
    new ReindexController(
      previewReindexer = stores.previewReindexer,
      publishedReindexer = stores.publishedReindexer,
      config = configuration,
      controllerComponents = controllerComponents,
      system = actorSystem
    )

  }
}
