package pl.lambada.songsync.util.ext

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build

/**
 * Extension function to get the version name of the application.
 *
 * @return The version name as a [String].
 */
fun Context.getVersion(): String {
    val pInfo: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
    } else {
        @Suppress("deprecation")
        packageManager.getPackageInfo(packageName, 0)
    }
    return pInfo.versionName.toString()
}

/** Whether the phone has any network that reaches the internet (Wi-Fi, mobile data, VPN, cable). */
fun Context.isOnline(): Boolean {
    val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        return manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }
    @Suppress("deprecation")
    return manager.activeNetworkInfo?.isConnected == true
}
