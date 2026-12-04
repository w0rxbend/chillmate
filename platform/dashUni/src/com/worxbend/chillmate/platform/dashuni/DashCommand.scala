package com.worxbend.chillmate.platform.dashuni

import wvlet.uni.cli.launcher.argument

final case class DashCommand(
    @argument(name = "base", description = "Platform origin, for example http://127.0.0.1:8080")
    base: String
)
