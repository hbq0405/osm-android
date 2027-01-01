package com.onestopmedia.osm.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ServerPublicInfo(
    @SerialName("Id") val id: String = "",
    @SerialName("ServerName") val serverName: String = "OSM",
    @SerialName("ProductName") val productName: String? = null,
    @SerialName("Version") val version: String? = null,
    @SerialName("LocalAddress") val localAddress: String? = null,
    @SerialName("TvApiVersion") val tvApiVersion: String? = null,
) {
    val isOsmServer: Boolean
        get() {
            val product = (productName ?: "").lowercase()
            return !tvApiVersion.isNullOrBlank() ||
                product.contains("osm") ||
                product.contains("onestop") ||
                product.contains("etk")
        }
}

@Serializable
data class TvDiscoveryInfo(
    @SerialName("ProductName") val productName: String? = null,
    @SerialName("MediaServerAddress") val mediaServerAddress: String? = null,
    @SerialName("MediaServerPort") val mediaServerPort: Int? = null,
    @SerialName("ApiPort") val apiPort: Int? = null,
)

@Serializable
data class ServerBranding(
    @SerialName("ServerName") val serverName: String? = null,
    @SerialName("theme_color") val themeColor: String? = null,
)

@Serializable
data class UserPolicy(
    @SerialName("IsAdministrator") val isAdministrator: Boolean = false,
    @SerialName("IsDisabled") val isDisabled: Boolean = false,
    @SerialName("EnableAllFolders") val enableAllFolders: Boolean = true,
    @SerialName("EnableMediaPlayback") val enableMediaPlayback: Boolean = true,
    @SerialName("EnableContentDeletion") val enableContentDeletion: Boolean = false,
)

@Serializable
data class TvPermissions(
    @SerialName("CanDiscover") val canDiscover: Boolean = false,
    @SerialName("CanRefreshMetadata") val canRefreshMetadata: Boolean = false,
    @SerialName("CanDeleteMedia") val canDeleteMedia: Boolean = false,
)

@Serializable
data class OsmUser(
    @SerialName("Id") val id: String = "",
    @SerialName("Name") val name: String = "",
    @SerialName("ServerId") val serverId: String? = null,
    @SerialName("PrimaryImageTag") val primaryImageTag: String? = null,
    @SerialName("Policy") val policy: UserPolicy? = null,
    @SerialName("TvPermissions") val tvPermissions: TvPermissions? = null,
    @SerialName("PrivateAccount") val privateAccount: Boolean = false,
    @SerialName("HasMusicLibrary") val hasMusicLibrary: Boolean = false,
) {
    val isAdministrator: Boolean get() = policy?.isAdministrator == true
    val hasDiscoveryAccess: Boolean get() = tvPermissions?.canDiscover == true
    val canDiscover: Boolean get() = isAdministrator || hasDiscoveryAccess
    val canRefreshMetadata: Boolean get() = isAdministrator || tvPermissions?.canRefreshMetadata == true
    val canDeleteMedia: Boolean get() = isAdministrator || policy?.enableContentDeletion == true || tvPermissions?.canDeleteMedia == true
}

@Serializable
data class AuthResponse(
    @SerialName("User") val user: OsmUser,
    @SerialName("AccessToken") val accessToken: String,
    @SerialName("ServerId") val serverId: String? = null,
    @SerialName("PrivateAccount") val privateAccount: Boolean = false,
)

data class ProbedInstance(
    val address: String,
    val serverId: String,
    val serverName: String,
    val isOsm: Boolean = true,
) {
    val normalizedAddress: String = OsmUrlNormalizer.normalizeBaseUrl(address)
}
