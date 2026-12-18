package controllers

import com.gu.media.Permissions._
import com.gu.media.{MediaAtomMakerPermissionsProvider, Permissions}
import com.gu.pandahmac.HMACAuthActions
import com.gu.pandomainauth.action.UserRequest
import com.gu.pandomainauth.model.User
import data.UnpackedDataStores
import play.api.mvc._
import com.gu.permissions.PermissionDefinition

import scala.concurrent.{ExecutionContext, Future}

trait AtomController extends BaseController with UnpackedDataStores {
  val authActions: HMACAuthActions
  val permissions: MediaAtomMakerPermissionsProvider

  val controllerComponents: ControllerComponents

  implicit lazy val ec: ExecutionContext = defaultExecutionContext

  import authActions.APIAuthAction

  object LookupPermissions
      extends ActionBuilder[UploadUserRequest, AnyContent] {
    override def invokeBlock[A](
        request: Request[A],
        block: UploadUserRequest[A] => Future[Result]
    ): Future[Result] = {
      APIAuthAction.invokeBlock(
        request,
        { req: UserRequest[A] =>
          block(
            UploadUserRequest(req.user, request, permissions.getAll(req.user))
          )
        }
      )
    }

    override def parser: BodyParser[AnyContent] =
      controllerComponents.parsers.defaultBodyParser

    override protected def executionContext: ExecutionContext =
      controllerComponents.executionContext
  }

  class PermissionedAction(permission: PermissionDefinition)
      extends ActionBuilder[UserRequest, AnyContent] {
    override def invokeBlock[A](
        request: Request[A],
        block: UserRequest[A] => Future[Result]
    ): Future[Result] = {
      APIAuthAction.invokeBlock(
        request,
        { req: UserRequest[A] =>
          if (permissions.hasPermission(permission, req.user)) block(req)
          else
            Future.successful(
              Unauthorized(
                s"User ${req.user.email} is not authorised for permission ${permission.name}"
              )
            )
        }
      )
    }

    override def parser: BodyParser[AnyContent] =
      controllerComponents.parsers.defaultBodyParser

    override protected def executionContext: ExecutionContext =
      controllerComponents.executionContext
  }

  val CanDeleteAtom: ActionBuilder[UserRequest, AnyContent] =
    new PermissionedAction(deleteAtom)

  case class UploadUserRequest[A](
      val user: User,
      request: Request[A],
      permissions: Permissions
  ) extends WrappedRequest[A](request)

}
