package dev.paddock.security

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** What Android asks the person before an app may reach other devices on their network, or null where it doesn't. */
val networkPermission: String? = if (Build.VERSION.SDK_INT >= 37) Manifest.permission.ACCESS_LOCAL_NETWORK else null

/** Without it, connections to the network time out as if nothing were there. */
val Context.mayUseNetwork: Boolean
    get() = networkPermission == null || checkSelfPermission(networkPermission) == PackageManager.PERMISSION_GRANTED
