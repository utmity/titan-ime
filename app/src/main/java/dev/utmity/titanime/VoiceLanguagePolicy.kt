package dev.utmity.titanime

internal object VoiceLanguagePolicy {
    const val JAPANESE = "ja-JP"
    const val ENGLISH = "en-US"

    // Android ERROR_CLIENT / LANGUAGE_NOT_SUPPORTED / LANGUAGE_UNAVAILABLE.
    private val retryableSwitchErrors = setOf(5, 12, 13)

    fun primary(preference: String, deviceLanguage: String) = when (preference) {
        "ja" -> JAPANESE
        "en" -> ENGLISH
        else -> deviceLanguage.ifBlank { JAPANESE }
    }
    // Retry once without optional switching, never loop on network/mic/no-match errors.
    fun retryWithoutSwitch(automatic: Boolean, error: Int) = automatic && error in retryableSwitchErrors

    // SpeechRecognizer error constants kept as raw integers so this policy stays
    // usable in plain JVM tests without the Android framework.
    fun describeError(error: Int) = when (error) {
        1 -> "通信がタイムアウトしました"
        2 -> "ネットワークに接続できませんでした"
        3 -> "音声の録音に失敗しました"
        4 -> "認識サーバーでエラーが発生しました"
        5 -> "音声認識クライアントでエラーが発生しました"
        6 -> "音声が検出されませんでした"
        7 -> "音声を認識できませんでした"
        8 -> "音声認識サービスが使用中です"
        9 -> "マイクの利用が許可されていません"
        10 -> "リクエストが多すぎます。しばらく待って再試行してください"
        11 -> "認識サーバーとの接続が切れました"
        12 -> "指定した言語に対応していません"
        13 -> "指定した言語を利用できません"
        14 -> "言語の対応状況を確認できません"
        else -> "不明なエラー"
    }
}
