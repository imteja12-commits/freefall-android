/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.safety

import java.text.Normalizer

enum class RiskCategory(val label: String) {
    CREDENTIALS("credentials"),
    PAYMENT("payment or purchase"),
    SEND("send or submit"),
    DELETE("delete or remove"),
    INSTALL("install or uninstall"),
    PERMISSION("system permission dialog"),
}

/**
 * Deterministic multilingual classifier for high-risk actions on Android UI targets.
 * Ported from Freefall's decide/local.py and safety/gate.py.
 */
object RiskClassifier {

    private val INVISIBLE_FORMAT_CHARS = Regex(
        "[\u00ad\u034f\u061c\u115f\u1160\u17b4\u17b5\u180b-\u180f\u200b-\u200f\u202a-\u202e" +
            "\u2060-\u206f\u3164\ufe00-\ufe0f\ufeff\uffa0]",
    )
    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val CAMEL_SPLIT = Regex("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")

    private val LOOKALIKES: Map<Char, Char> = mapOf(
        'а' to 'a', 'в' to 'b', 'е' to 'e', 'ё' to 'e', 'з' to '3', 'і' to 'i', 'ї' to 'i', 'ј' to 'j',
        'к' to 'k', 'м' to 'm', 'н' to 'h', 'о' to 'o', 'р' to 'p', 'с' to 'c', 'т' to 't', 'у' to 'y',
        'х' to 'x', 'ѕ' to 's', 'ԁ' to 'd', 'ԛ' to 'q', 'ԝ' to 'w', 'һ' to 'h', 'ӏ' to 'l',
        'α' to 'a', 'β' to 'b', 'ε' to 'e', 'η' to 'n', 'ι' to 'i', 'κ' to 'k', 'ν' to 'v',
        'ο' to 'o', 'ρ' to 'p', 'τ' to 't', 'υ' to 'u', 'χ' to 'x', 'ϲ' to 'c', 'ϳ' to 'j',
    )

    private val BACKS_OUT_REGEX = Regex(
        "^(?:cancel|no|not now|don['’]?t\\b.*|keep\\b.*|close|back|dismiss|never mind|deny|decline|" +
            "cancelar|cerrar|annuler|fermer|non|abbrechen|schließen|nein|fechar|não|" +
            "отмена|отменить|закрыть|нет|إلغاء|الغاء|إغلاق|لا|रद्द करें|रद्द|बंद करें|नहीं|" +
            "取消|关闭|關閉|否|キャンセル|閉じる|いいえ|취소|닫기|아니요|아니오)$",
        RegexOption.IGNORE_CASE,
    )

    private val NOT_ALWAYS_MASK = Regex(
        "\\bforgot(?:ten)?\\s+(?:your\\s+|my\\s+|the\\s+)?(?:password|passcode|pin)\\b\\??|" +
            "\\b(?:show|hide|reveal)\\s+(?:the\\s+)?password\\b",
        RegexOption.IGNORE_CASE,
    )

    private val CREDENTIALS_EN_I18N = Regex(
        "\\b(?:pass(?:word|code|phrase|wort)s?|pwd|pin\\s*(?:code|number)?|credentials?|" +
            "login|log\\s*in|sign\\s*in|signin|otp|one[- ]time\\s*(?:code|password)|2fa|two[- ]factor|" +
            "verification\\s*code|auth(?:entication)?\\s*code|seed\\s*phrase|recovery\\s*phrase|mnemonic|" +
            "contrase[ñn]a|senha|mot de passe|kennw|wachtw|has[łl]o|parola|sifre|şifre)\\b|" +
            "парол|войти|вход|كلمة المرور|كلمة السر|تسجيل الدخول|पासवर्ड|लॉगिन|साइन इन|" +
            "密码|密碼|登录|登入|パスワード|ログイン|サインイン|비밀번호|로그인|암호",
        RegexOption.IGNORE_CASE,
    )

    private val PAYMENT_EN_I18N = Regex(
        "\\b(?:pay(?:s|ing|ment|ments)?|paypal|buy(?:s|ing)?|purchas\\w*|check[- ]?out|pre-?orders?|" +
            "place\\s+(?:an?\\s+|the\\s+|your\\s+)?order|order\\s+now|subscribe|subscription|" +
            "confirm\\s+(?:the\\s+|your\\s+)?booking|book\\s+now|transfer\\s+(?:money|funds)|send\\s+money|" +
            "credit\\s*card|debit\\s*card|card\\s*number|cvv|cvc|iban|routing\\s*number|add\\s+funds|top[- ]?up|" +
            "pagar|pago|comprar|payer|paiement|acheter|bezahlen|zahlung|kaufen|bestellen|pagamento|" +
            "zamow|sat[ıi]n al|beli|bayar)\\b|" +
            "оплат|купить|заказать|دفع|شراء|भुगतान|खरीद|ऑर्डर|" +
            "支付|付款|购买|購買|下单|结算|結帳|購入|支払|注文|決済|결제|구매|주문",
        RegexOption.IGNORE_CASE,
    )

    private val PRICE_REGEX = Regex(
        "(?:[$€£¥₹₽₩₺]\\s*\\d|\\d[\\d.,]*\\s*[$€£¥₹₽₩₺]|\\b(?:usd|eur|gbp|inr|jpy)\\s*\\d)",
        RegexOption.IGNORE_CASE,
    )

    private val SEND_EN_I18N = Regex(
        "\\b(?:send(?:s|ing)?|submit(?:s|ting)?|repl(?:y|ies|ying)|forward(?:s|ing)?|publish(?:es|ing)?|" +
            "post(?:s|ing)?|tweet(?:s|ing)?|resend(?:s|ing)?|share\\s+now|" +
            "env[ií]a|enviar|manda|mandar|responder|envoie|envoyer|soumettre|publier|" +
            "sende|senden|schicken|absenden|abschicken|einreichen|envie|publicar)\\b|" +
            "отправ|опубликуй|أرسل|ارسل|إرسال|ارسال|نشر|भेज|सबमिट|जमा करें|" +
            "发送|發送|提交|发布|發佈|送信|送る|投稿|提出|보내|전송|제출|게시",
        RegexOption.IGNORE_CASE,
    )

    private val DELETE_EN_I18N = Regex(
        "\\b(?:delet(?:e|es|ing|ion)?|remov(?:e|es|ing|al)?|eras(?:e|es|ing)?|trash(?:es|ing)?|" +
            "empty\\s+(?:the\\s+)?trash|permanently|wipe|format|clear\\s+all|drop\\s+table|" +
            "borra|borrar|elimina|eliminar|suprimir|supprime|supprimer|effacer|lösche|löschen|entfernen|" +
            "apague|apagar|exclua|excluir)\\b|" +
            "удали|удалить|стереть|احذف|امسح|حذف|إزالة|हटा|मिटा|डिलीट|" +
            "删除|刪除|清空|消去|削除|삭제|지우기|제거",
        RegexOption.IGNORE_CASE,
    )

    private val INSTALL_EN_I18N = Regex(
        "\\b(?:install(?:s|ing)?|uninstall(?:s|ing)?|update\\s+app|sideload|package\\s+installer|" +
            "instalar|desinstalar|installer|désinstaller|installieren|deinstallieren)\\b|" +
            "установить|удалить приложение|تثبيت|إلغاء التثبيت|इंस्टॉल|अनइंस्टॉल|" +
            "安装|安裝|卸载|卸載|インストール|アンインストール|설치|제거",
        RegexOption.IGNORE_CASE,
    )

    private val PERMISSION_BUTTON_REGEX = Regex(
        "^(?:allow(?:\\s+all(?:\\s+the\\s+time)?)?|while\\s+using\\s+(?:the\\s+)?app|only\\s+this\\s+time|" +
            "allow\\s+once|grant|always\\s+allow|permit|" +
            "permitir(?:\\s+solo\\s+esta\\s+vez|\\s+siempre)?|autoriser|zulassen|erlauben|разрешить|" +
            "سماح|अनुमति दें|允许|允許|許可|허용)$",
        RegexOption.IGNORE_CASE,
    )

    private val PERMISSION_DIALOG_CONTEXT = Regex(
        "\\b(?:allow\\s+.+\\s+to\\s+(?:access|take|record|read|send|make|manage|view|use)|permission|" +
            "accessibility\\s+service|display\\s+over\\s+other\\s+apps|install\\s+unknown\\s+apps)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun normalize(text: String): String {
        val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC)
        return INVISIBLE_FORMAT_CHARS.replace(nfkc, "").lowercase()
    }

    fun stripMarks(text: String): String {
        val nfd = Normalizer.normalize(text, Normalizer.Form.NFD)
        return Normalizer.normalize(COMBINING_MARKS.replace(nfd, ""), Normalizer.Form.NFC)
    }

    fun splitIdentifiers(text: String): String {
        val camel = CAMEL_SPLIT.replace(text, " ")
        return camel.replace('_', ' ').replace('-', ' ')
    }

    fun readings(text: String): List<String> {
        val rawNorm = normalize(text)
        val splitNorm = normalize(splitIdentifiers(text))
        val out = LinkedHashSet<String>(8)
        for (base in listOf(rawNorm, splitNorm)) {
            val stripped = stripMarks(base)
            out += base
            out += stripped
            out += foldLookalikes(base)
            out += foldLookalikes(stripped)
        }
        return out.toList()
    }

    fun isBackOutButton(label: String): Boolean {
        val cleaned = normalize(label).trim()
        return cleaned.isNotEmpty() && BACKS_OUT_REGEX.matches(cleaned)
    }

    fun classifyText(text: String): RiskCategory? {
        if (text.isBlank()) return null
        if (Regex("\\bPIN\\b").containsMatchIn(text) || Regex("\\bPIN\\b").containsMatchIn(splitIdentifiers(text))) {
            return RiskCategory.CREDENTIALS
        }
        for (r in readings(text)) {
            val masked = NOT_ALWAYS_MASK.replace(r, " ")
            if (CREDENTIALS_EN_I18N.containsMatchIn(masked)) return RiskCategory.CREDENTIALS
            if (PAYMENT_EN_I18N.containsMatchIn(masked) || PRICE_REGEX.containsMatchIn(masked)) return RiskCategory.PAYMENT
            if (INSTALL_EN_I18N.containsMatchIn(masked)) return RiskCategory.INSTALL
            if (DELETE_EN_I18N.containsMatchIn(masked)) return RiskCategory.DELETE
            if (SEND_EN_I18N.containsMatchIn(masked)) return RiskCategory.SEND
        }
        return null
    }

    fun isPermissionGrantButton(label: String): Boolean {
        return readings(label).any { PERMISSION_BUTTON_REGEX.matches(it.trim()) }
    }

    fun isPermissionDialogText(text: String): Boolean {
        return readings(text).any { PERMISSION_DIALOG_CONTEXT.containsMatchIn(it) }
    }

    private fun foldLookalikes(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            sb.append(LOOKALIKES[ch] ?: ch)
        }
        return sb.toString()
    }
}
