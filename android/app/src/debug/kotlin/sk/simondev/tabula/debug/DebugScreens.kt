package sk.simondev.tabula.debug

import androidx.compose.runtime.Composable
import sk.simondev.tabula.appshell.LaunchView
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.imports.ImportEval

/** Routes for `android/tools/shot.sh`. The design gallery's parts can be opened one by one. */
val debugScreens: Map<String, @Composable () -> Unit> = mapOf(
    "debug-developer" to { NavigationStack { DeveloperScreen() } },
    "launch" to { LaunchView() },
    "debug.attachments" to { AttachmentsSample() },
    "debug.attachments.recorder" to { RecorderSample() },
    "debug.import-eval" to { ImportEval() },
    "debug.format-check" to { FormatCheck() },
    "debug.design" to { DesignGallery(0) },
    "debug.design.controls" to { DesignGallery(1) },
    "debug.design.icons" to { DesignGallery(2) },
    "debug.design.editor" to { DesignGallery(3) },
    "debug.design.settings" to { SettingsReplica() },
    "debug.design.new-task" to { NewTaskReplica() },
    "debug.design.exams" to { ExamsReplica() },
    "debug.design.edit-lesson" to { EditLessonReplica() },
    "debug.design.menu" to { OverlaySample("menu") },
    "debug.design.alert" to { OverlaySample("alert") },
    "debug.design.dialog" to { OverlaySample("dialog") },
    "debug.design.date" to { OverlaySample("date") },
    "debug.design.time" to { OverlaySample("time") },
    "debug.design.color" to { OverlaySample("color") },
    "debug.design.medium" to { OverlaySample("medium") },
    "debug.design.push" to { OverlaySample("push") },
    "debug.pin-widgets" to { PinWidgets() },
    "widgets.gallery" to { WidgetGallery(GalleryPage.Daytime) },
    "widgets.gallery-evening" to { WidgetGallery(GalleryPage.Evening) },
    "widgets.gallery-pro" to { WidgetGallery(GalleryPage.Pro) },
    "widgets.gallery-today" to { WidgetGallery(GalleryPage.Today) },
    "widgets.gallery-homework" to { WidgetGallery(GalleryPage.Homework) },
    "widgets.gallery-exam" to { WidgetGallery(GalleryPage.Exam) },
    "widgets.gallery-live" to { LiveUpdateGallery(exams = false) },
    "widgets.gallery-live-exam" to { LiveUpdateGallery(exams = true) },
)
