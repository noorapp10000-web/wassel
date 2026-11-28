package com.seif.wassel

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.security.SecureRandom

/** Fun random identity per install: a unique fruit/animal nickname + cartoon emoji avatar. */
object Identity {
    private val NAMES = listOf(
        "مانجو", "موزة", "فراولة", "كيوي", "بطيخ", "برتقال", "عنب", "خوخ", "رمان", "تين",
        "بلح", "جوافة", "ليمون", "كمثرى", "مشمش", "شمام", "أناناس", "توت", "جوز هند", "فول سوداني",
        "أسد", "نمر", "صقر", "دولفين", "باندا", "ثعلب", "ذئب", "حصان", "غزال", "فيل",
        "زرافة", "تمساح", "سلحفاة", "أخطبوط", "بومة", "سنجاب", "قنفذ", "جمل", "كنغر", "بطريق"
    )
    private val EMOJIS = listOf(
        "🥭", "🍌", "🍓", "🥝", "🍉", "🍊", "🍇", "🍑", "🍎", "🍍", "🥥", "🍋", "🍒", "🫐", "🥑",
        "🦁", "🐯", "🦅", "🐬", "🐼", "🦊", "🐺", "🐴", "🦌", "🐘", "🦒", "🐊", "🐢", "🐙",
        "🦉", "🐿️", "🦔", "🐪", "🦘", "🐧", "🦜", "🐳", "🦈", "🦩", "🐝", "🦋"
    )
    private val COLORS = listOf(
        0xFF3DDAD7, 0xFF6C8CFF, 0xFFFFA24C, 0xFFFF6B6B, 0xFF9B7BFF, 0xFF4ADE80, 0xFFFBBF24,
        0xFFF472B6, 0xFF38BDF8, 0xFFA3E635, 0xFFFB7185, 0xFF2DD4BF, 0xFF818CF8, 0xFFFACC15
    )

    private val rnd = SecureRandom()

    data class Id(val name: String, val emoji: String, val color: Long)

    fun get(ctx: Context): Id {
        val p = ctx.getSharedPreferences("wassel", Context.MODE_PRIVATE)
        var name = p.getString("id_name", null)
        var emoji = p.getString("id_emoji", null)
        var color = p.getLong("id_color", 0L)
        if (name == null || emoji == null || color == 0L) {
            val i = rnd.nextInt(NAMES.size)
            name = NAMES[i] + " " + (100 + rnd.nextInt(900))   // رقم بيضمن عدم التكرار بين الأجهزة
            emoji = EMOJIS[i % EMOJIS.size]
            color = COLORS[rnd.nextInt(COLORS.size)]
            p.edit().putString("id_name", name).putString("id_emoji", emoji).putLong("id_color", color).apply()
        }
        return Id(name, emoji, color)
    }

    fun setName(ctx: Context, name: String) {
        ctx.getSharedPreferences("wassel", Context.MODE_PRIVATE).edit().putString("id_name", name.trim().ifBlank { get(ctx).name }).apply()
    }

    fun shuffle(ctx: Context) {
        val p = ctx.getSharedPreferences("wassel", Context.MODE_PRIVATE)
        val i = rnd.nextInt(NAMES.size)
        p.edit().putString("id_name", NAMES[i] + " " + (100 + rnd.nextInt(900)))
            .putString("id_emoji", EMOJIS[i % EMOJIS.size])
            .putLong("id_color", COLORS[rnd.nextInt(COLORS.size)]).apply()
    }
}

@Composable
fun Avatar(emoji: String, color: Long, size: Dp = 44.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(Color(color).copy(alpha = 0.25f)), contentAlignment = Alignment.Center) {
        Text(emoji, fontSize = (size.value * 0.52).sp)
    }
}
