package uk.zjd.cloudpass

import uk.zjd.signin.SignIn

/**
 * Аккаунт, которым входят в Pass (владелец 16.12.2026: «оба аккаунта в каждой программе»): у Vice VPN и Cloud VPN свои
 * люди, своя база и свой бот — вход в одном ничего не значит в другом. Токен сервера хранилища (/cabinet/app/pass-token)
 * берётся у кабинета выбранного аккаунта; сервер (pass.zjd.uk / pass.0nn.us) один, он сам различает аккаунт по подписи
 * токена, хранилище Vice отдельное. Менять — только без входа. Образец — Vice Me 2.1.1 (CabinetAccount).
 */
enum class CabinetAccount(
    val id: String,
    val title: String,
    val bot: String,
    /** кабинет аккаунта: основной адрес и пара на втором релее */
    val origins: List<String>,
    /** как его называет общий вход наших приложений (uk.zjd.signin) */
    val signIn: String,
) {
    VICE("vice", "Vice VPN", "vicevpnrobot", listOf("https://vice.zjd.uk", "https://vicecabinet.0nn.us"), SignIn.VICE),
    CLOUD("cloud", "Cloud VPN", "CloudVPNsafebot", listOf("https://cabinet.zjd.uk", "https://cabinet.0nn.us"), SignIn.CLOUD);

    companion object {
        fun of(id: String?): CabinetAccount? = values().firstOrNull { it.id == id }
    }
}
