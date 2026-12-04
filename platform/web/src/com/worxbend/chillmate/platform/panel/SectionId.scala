package com.worxbend.chillmate.platform.panel

private[panel] enum SectionId(val domId: String, val title: String, val text: SectionText):
  case Hubs extends SectionId("hubs", "Hubs", SectionText("Loading hubs.", "No hubs.", "Hubs did not load"))
  case Sensors
      extends SectionId(
        "sensors",
        "Sensors",
        SectionText("Loading sensors.", "No sensors on this hub.", "Sensors did not load")
      )
  case Now extends SectionId("now", "Now", SectionText("Loading readings.", "No readings.", "Readings did not load"))
  case Samples
      extends SectionId(
        "samples",
        "Samples",
        SectionText("Loading samples.", "No samples in this window.", "Samples did not load")
      )
