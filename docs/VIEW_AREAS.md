# CarPlay dock position

Open **Settings → Display** to choose **Automatic**, **Driver’s side** or **Bottom**. Moving between the two fixed positions takes effect within the active session. Switching to or from Automatic takes effect after reconnecting.

For a fixed dock, CoPlay declares two full-canvas `viewAreas` on the main display, one for each dock edge. The areas have identical dimensions and origin, so selecting an area changes the dock edge while keeping video and touch geometry. Automatic uses the iPhone’s default placement on the full display. The ECARX 753 instrument display uses its own video stream.

The main display declaration sends `viewAreaStatusBarEdge` as 1 for Bottom or 2 for Driver’s side. Fixed positions enable `viewAreaTransitionControl`. A live change sends `updateViewArea` with the display UUID, area index, animation duration and adjacent area.
