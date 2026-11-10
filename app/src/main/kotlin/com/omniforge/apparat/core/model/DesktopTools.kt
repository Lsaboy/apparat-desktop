package com.omniforge.apparat.core.model

import com.omniforge.apparat.R

/**
 * The desktop tool list: every Android tool (ANDROID_TOOLS is the Android app's ALL_TOOLS, renamed
 * when the desktop build copies ToolModels.kt) followed by tools that only exist on desktop.
 * Home, search and the shared screens all read ALL_TOOLS, so desktop-only tools appear there
 * without any change to the Android app. Their text is in desktop-res/values/strings.xml.
 */
val DESKTOP_ONLY_TOOLS: List<ToolItem> = listOf(
    ToolItem(
        id = "batch_process",
        shortTitle = R.string.desktop_tool_batch_short,
        title = R.string.desktop_tool_batch,
        description = R.string.desktop_tool_batch_desc,
        category = ToolCategory.UTILITIES,
        route = "batch_process",
        badge = R.string.desktop_badge,
        keywords = listOf("batch", "bulk", "many", "multiple", "folder", "all", "mass", "queue", "compress", "convert", "shrink")
    ),
    ToolItem(
        id = "audio_convert",
        shortTitle = R.string.desktop_tool_audio_convert_short,
        title = R.string.desktop_tool_audio_convert,
        description = R.string.desktop_tool_audio_convert_desc,
        category = ToolCategory.VIDEO,
        route = "audio_convert",
        badge = R.string.desktop_badge,
        keywords = listOf("audio", "convert", "mp3", "m4a", "aac", "opus", "ogg", "flac", "wav", "music", "podcast", "normalize", "loudness", "volume")
    ),
    ToolItem(
        id = "audio_cut_join",
        shortTitle = R.string.desktop_tool_audio_cut_join_short,
        title = R.string.desktop_tool_audio_cut_join,
        description = R.string.desktop_tool_audio_cut_join_desc,
        category = ToolCategory.VIDEO,
        route = "audio_cut_join",
        badge = R.string.desktop_badge,
        keywords = listOf("audio", "trim", "cut", "join", "merge", "combine", "split", "silence", "mp3", "music", "podcast", "tracks", "songs")
    ),
    ToolItem(
        id = "video_rotate",
        shortTitle = R.string.desktop_tool_video_rotate_short,
        title = R.string.desktop_tool_video_rotate,
        description = R.string.desktop_tool_video_rotate_desc,
        category = ToolCategory.VIDEO,
        route = "video_rotate",
        badge = R.string.desktop_badge,
        keywords = listOf("rotate", "flip", "mirror", "sideways", "upside down", "speed", "fast", "slow", "timelapse", "slow motion", "90", "180")
    ),
    ToolItem(
        id = "watch_folder",
        shortTitle = R.string.desktop_tool_watch_folder,
        title = R.string.desktop_tool_watch_folder,
        description = R.string.desktop_tool_watch_folder_desc,
        category = ToolCategory.UTILITIES,
        route = "watch_folder",
        badge = R.string.desktop_badge,
        keywords = listOf("watch", "folder", "auto", "automatic", "hot folder", "monitor", "drop", "inbox", "batch", "background")
    ),
    ToolItem(
        id = "video_join",
        shortTitle = R.string.desktop_tool_video_join,
        title = R.string.desktop_tool_video_join,
        description = R.string.desktop_tool_video_join_desc,
        category = ToolCategory.VIDEO,
        route = "video_join",
        badge = R.string.desktop_badge,
        keywords = listOf("join", "merge", "combine", "concat", "concatenate", "append", "stitch", "clips")
    ),
    ToolItem(
        id = "video_crop",
        shortTitle = R.string.desktop_tool_video_crop,
        title = R.string.desktop_tool_video_crop,
        description = R.string.desktop_tool_video_crop_desc,
        category = ToolCategory.VIDEO,
        route = "video_crop",
        badge = R.string.desktop_badge,
        keywords = listOf("crop", "square", "vertical", "portrait", "story", "reel", "tiktok", "9:16", "16:9", "4:5", "aspect", "ratio")
    ),
    ToolItem(
        id = "video_resize",
        shortTitle = R.string.desktop_tool_video_resize_short,
        title = R.string.desktop_tool_video_resize,
        description = R.string.desktop_tool_video_resize_desc,
        category = ToolCategory.VIDEO,
        route = "video_resize",
        badge = R.string.desktop_badge,
        keywords = listOf("resolution", "resize", "scale", "downscale", "1080p", "720p", "4k", "fps", "frame rate", "framerate", "60", "30")
    ),
    ToolItem(
        id = "video_frames",
        shortTitle = R.string.desktop_tool_video_frames_short,
        title = R.string.desktop_tool_video_frames,
        description = R.string.desktop_tool_video_frames_desc,
        category = ToolCategory.VIDEO,
        route = "video_frames",
        badge = R.string.desktop_badge,
        keywords = listOf("frame", "frames", "extract", "screenshot", "still", "thumbnail", "contact sheet", "storyboard", "grid", "snapshot", "jpg", "png")
    )
)

val ALL_TOOLS: List<ToolItem> = ANDROID_TOOLS + DESKTOP_ONLY_TOOLS
