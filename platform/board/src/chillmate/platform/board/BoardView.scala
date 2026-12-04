package chillmate.platform.board

enum BoardView:
  case Loading
  case Empty
  case Failed(detail: String)
  case Ready(hubs: Vector[HubCard], hasMore: Boolean)
