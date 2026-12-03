package com.example.voice

import java.text.Normalizer
import java.util.Locale

/** Một thao tác hiểu được từ câu nói: bật/tắt một nhóm đèn. */
data class VoiceAction(val on: Boolean, val leds: List<Int>)

/**
 * Phân tích câu lệnh tiếng Việt thành các thao tác đèn.
 *
 * Ví dụ (defaultTarget = 0, tức "tất cả"):
 *  - "bật đèn"                    -> [bật 1,2,3,4]
 *  - "tắt đèn 2"                  -> [tắt 2]
 *  - "bật đèn một và đèn ba"      -> [bật 1,3]
 *  - "bật đèn 1 tắt đèn 4"        -> [bật 1], [tắt 4]
 *  - "tắt hết đèn" / "tắt tất cả" -> [tắt 1,2,3,4]
 *  - "mở đèn số hai"              -> [bật 2]
 *
 * Giữ nguyên dấu tiếng Việt khi so khớp vì "tắt" và "tất (cả)" chỉ khác nhau ở dấu.
 */
object VoiceCommandParser {

  private val ON_WORDS = setOf("bật", "mở", "bậc", "bập")      // "bậc/bập": nhận dạng hay nghe nhầm "bật"
  private val OFF_WORDS = setOf("tắt", "tắc", "tắp")
  private val ALL_SINGLE = setOf("hết", "tất", "toàn", "mọi")   // "tất cả", "toàn bộ", "mọi đèn" ("cả bốn" xử lý ở phần số)
  private val NUMBER_WORDS = mapOf(
    "1" to 1, "một" to 1, "mốt" to 1, "nhất" to 1,
    "2" to 2, "hai" to 2, "nhì" to 2,
    "3" to 3, "ba" to 3,
    "4" to 4, "bốn" to 4, "tư" to 4
  )

  /** Chuẩn hoá: chữ thường, dạng dấu NFC, bỏ dấu câu, tách "đèn1" thành "đèn 1". */
  fun normalize(text: String): List<String> {
    val s = Normalizer.normalize(text, Normalizer.Form.NFC).lowercase(Locale.forLanguageTag("vi-VN"))
      .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
      .replace(Regex("(\\p{L})(\\d)"), "$1 $2")
      .replace(Regex("(\\d)(\\p{L})"), "$1 $2")
    return s.split(Regex("\\s+")).filter { it.isNotBlank() }
  }

  /**
   * @param defaultTarget đèn dùng khi câu không nói số đèn: 0 = tất cả, 1..4 = đèn đó.
   * @return danh sách thao tác, rỗng nếu không hiểu câu nói.
   */
  fun parse(text: String, defaultTarget: Int = 0): List<VoiceAction> {
    val tokens = normalize(text)
    val result = mutableListOf<VoiceAction>()

    var action: Boolean? = null          // true = bật, false = tắt
    val leds = linkedSetOf<Int>()
    var all = false
    val orphanLeds = linkedSetOf<Int>()  // Số đèn nói trước động từ: "đèn 2 tắt đi"
    var orphanAll = false

    fun flush() {
      val a = action ?: return
      val target = when {
        all -> listOf(1, 2, 3, 4)
        leds.isNotEmpty() -> leds.sorted()
        defaultTarget in 1..4 -> listOf(defaultTarget)
        else -> listOf(1, 2, 3, 4)
      }
      result += VoiceAction(a, target)
    }

    for ((i, w) in tokens.withIndex()) {
      val next = tokens.getOrNull(i + 1)
      val prev = tokens.getOrNull(i - 1)
      when {
        w in ON_WORDS || w in OFF_WORDS -> {
          flush()
          action = w in ON_WORDS
          leds.clear(); all = false
          if (orphanLeds.isNotEmpty() || orphanAll) {     // Gắn số đèn đã nói trước đó
            leds.addAll(orphanLeds); all = orphanAll
            orphanLeds.clear(); orphanAll = false
          }
        }
        // "tất cả", "hết", "toàn bộ", "mọi", "cả bốn"
        w in ALL_SINGLE && (w != "tất" || next == "cả") && (w != "toàn" || next == "bộ") -> {
          if (action != null) all = true else orphanAll = true
        }
        // Nhận dạng có thể gộp "đèn một hai" thành "đèn 12": tách từng chữ số 1..4
        w.length in 2..4 && w.all { it in '1'..'4' } && prev in setOf("đèn", "số", "và") -> {
          w.forEach { c -> if (action != null) leds.add(c - '0') else orphanLeds.add(c - '0') }
        }
        w in NUMBER_WORDS -> {
          // Chỉ nhận số khi đứng sau "đèn", "số", "thứ" hoặc ngay sau một số khác ("đèn 1 2 3")
          // để "ba" trong câu khác hoặc "một" mang nghĩa mạo từ không bị hiểu nhầm.
          val ctx = prev in setOf("đèn", "số", "thứ", "và", "với", "cả", "luôn") ||
            (prev != null && prev in NUMBER_WORDS) || w.first().isDigit()
          if (ctx) {
            val n = NUMBER_WORDS.getValue(w)
            if (prev == "cả" && n == 4) {                 // "cả bốn đèn" = tất cả
              if (action != null) all = true else orphanAll = true
            } else if (action != null) leds.add(n) else orphanLeds.add(n)
          }
        }
      }
    }
    flush()
    return result
  }

  /** Câu xác nhận ngắn để hiển thị và đọc lên. */
  fun describe(actions: List<VoiceAction>): String = actions.joinToString(", ") { a ->
    val verb = if (a.on) "bật" else "tắt"
    val nums = a.leds.map { it.toString() }
    val list = if (nums.size <= 1) nums.joinToString() else nums.dropLast(1).joinToString(", ") + " và " + nums.last()
    if (a.leds.size == 4) "$verb tất cả đèn" else "$verb đèn $list"
  }.replaceFirstChar { it.uppercase() }
}
