package chillmate.platform.http

import wvlet.uni.http.HttpMethod
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.http.router.RouterHandler
import wvlet.uni.http.rpc.RPCHandler
import wvlet.uni.http.rpc.RPCRouter
import wvlet.uni.rx.Rx

/** REST, the Uni router, and RPC share one handler. withRPCHandler would replace REST. */
final class UniDispatch(surface: UniRouterSurface, progress: LoopProgress):
  private val router = UniRouterSurface.router
  private val routerHandler = RouterHandler.withControllers(router, surface)
  private val rpcRouter = RPCRouter.of[LoopProgress](progress)
  private val rpcHandler = RPCHandler(rpcRouter)

  def handle(request: Request, aip: Request => Response): Rx[Response] =
    val path = UniPaths.requestPath(request.path)
    val local = if path == request.path then request else request.withUri(path)
    if rpcOwns(local.method, path) then rpcHandler.handle(local)
    else if routerOwns(local.method, path) then routerHandler.handle(local)
    else Rx.single(aip(request))

  private def rpcOwns(method: HttpMethod, path: String): Boolean =
    method == HttpMethod.POST && rpcRouter.routes.exists(_.path == path)

  private def routerOwns(method: HttpMethod, path: String): Boolean =
    router.routes.exists(route => route.method == method && route.pathPattern == path)
