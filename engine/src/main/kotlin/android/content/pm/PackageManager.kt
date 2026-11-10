package android.content.pm

/** Desktop stand-in: the app's version, and no phone hardware such as a camera. */
object PackageManager {
    const val PERMISSION_GRANTED = 0
    const val PERMISSION_DENIED = -1
    const val FEATURE_CAMERA_ANY = "android.hardware.camera.any"

    /** Set by the desktop app at start-up. */
    @Volatile
    var versionName: String = "dev"

    fun getPackageInfo(packageName: String, flags: Int): PackageInfo = PackageInfo(versionName)

    fun hasSystemFeature(name: String): Boolean = false
}

class PackageInfo(@JvmField val versionName: String) {
    val longVersionCode: Long get() = 0L
}
