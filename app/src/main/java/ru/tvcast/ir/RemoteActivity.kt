package ru.tvcast.ir

import android.content.Context
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import ru.tvcast.databinding.ActivityRemoteBinding

/**
 * ИК‑пульт с мастером настройки, как «Виртуальный пульт ПДУ» в ColorOS:
 * марка → «нажмите кнопку» → «телевизор отреагировал?» → следующий набор кодов.
 */
class RemoteActivity : AppCompatActivity() {

    private lateinit var b: ActivityRemoteBinding
    private lateinit var ir: IrSender
    private val prefs by lazy { getSharedPreferences("ir", Context.MODE_PRIVATE) }

    // Состояние проверки
    private var candidates: List<CodeSet> = emptyList()
    private var candidateIndex = 0
    private var testStepIndex = 0
    private val testKeys = listOf(
        Key.POWER to "Направьте телефон на телевизор\nи нажмите кнопку питания",
        Key.VOL_UP to "Теперь нажмите «Громкость +»",
        Key.CH_UP to "И последняя проверка: «Канал +»\n(или стрелка — если ТВ в меню)",
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityRemoteBinding.inflate(layoutInflater)
        setContentView(b.root)
        title = "ИК‑пульт"
        ir = IrSender(this)

        if (!ir.available) {
            show(b.noIr)
            return
        }

        buildBrandList()
        b.testKey.setOnClickListener { pressTestKey() }
        b.btnYes.setOnClickListener { answer(true) }
        b.btnNo.setOnClickListener { answer(false) }
        b.btnPowerBack.setOnClickListener { candidates.getOrNull(candidateIndex)?.let { send(it, Key.POWER, b.btnPowerBack) } }
        b.btnTestCancel.setOnClickListener { show(b.paneBrands) }
        b.btnReset.setOnClickListener {
            prefs.edit().remove("set").apply()
            show(b.paneBrands)
        }

        val saved = IrCodes.byId(prefs.getString("set", null))
        if (saved != null) openRemote(saved) else show(b.paneBrands)
    }

    private fun show(pane: View) {
        listOf(b.paneBrands, b.paneTest, b.paneRemote, b.noIr).forEach {
            it.visibility = if (it === pane) View.VISIBLE else View.GONE
        }
    }

    // ---------- Мастер ----------

    private fun buildBrandList() {
        IrCodes.brands.forEach { (name, ids) ->
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            btn.text = name
            btn.textSize = 16f
            btn.setOnClickListener {
                val list = ids?.mapNotNull { IrCodes.byId(it) } ?: IrCodes.sets
                startTest(list)
            }
            b.brandList.addView(btn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56)))
        }
    }

    private fun startTest(list: List<CodeSet>) {
        candidates = list
        candidateIndex = 0
        testStepIndex = 0
        show(b.paneTest)
        renderTest()
    }

    private fun renderTest() {
        val (key, text) = testKeys[testStepIndex]
        b.testStep.text = "Набор кодов ${candidateIndex + 1} из ${candidates.size} · проверка ${testStepIndex + 1} из ${testKeys.size}"
        b.testText.text = text
        b.testKey.text = key.label
        b.testKey.textSize = if (key.label.length > 2) 22f else 40f
        b.testQuestion.visibility = View.INVISIBLE
        b.answerRow.visibility = View.INVISIBLE
        b.btnPowerBack.visibility = if (testStepIndex > 0) View.VISIBLE else View.GONE
    }

    private fun pressTestKey() {
        val set = candidates.getOrNull(candidateIndex) ?: return
        val key = testKeys[testStepIndex].first
        send(set, key, b.testKey)
        b.testQuestion.visibility = View.VISIBLE
        b.answerRow.visibility = View.VISIBLE
    }

    private fun answer(yes: Boolean) {
        if (yes) {
            testStepIndex++
            if (testStepIndex >= testKeys.size) {
                val set = candidates[candidateIndex]
                prefs.edit().putString("set", set.id).apply()
                Toast.makeText(this, "Готово! Пульт настроен", Toast.LENGTH_SHORT).show()
                openRemote(set)
            } else renderTest()
        } else {
            candidateIndex++
            testStepIndex = 0
            if (candidateIndex >= candidates.size) {
                showNothingFound()
            } else renderTest()
        }
    }

    private fun showNothingFound() {
        b.testStep.text = ""
        b.testText.text = "Подходящий набор не найден 😕\n\nПопробуйте все наборы кодов или подойдите ближе к телевизору (2–4 м, направьте верх телефона на ТВ)."
        b.testKey.text = "↻"
        b.testKey.textSize = 40f
        b.testKey.setOnClickListener {
            b.testKey.setOnClickListener { pressTestKey() }
            startTest(IrCodes.sets)
        }
        b.testQuestion.visibility = View.INVISIBLE
        b.answerRow.visibility = View.INVISIBLE
        b.btnPowerBack.visibility = View.GONE
    }

    // ---------- Пульт ----------

    private fun openRemote(set: CodeSet) {
        b.remoteTitle.text = "Пульт · ${set.title}"
        b.keys.removeAllViews()
        val rows = listOf(
            listOf(Key.POWER, Key.INPUT, Key.MUTE),
            listOf(null, Key.UP, null),
            listOf(Key.LEFT, Key.OK, Key.RIGHT),
            listOf(null, Key.DOWN, null),
            listOf(Key.BACK, Key.HOME, Key.MENU),
            listOf(Key.VOL_UP, null, Key.CH_UP),
            listOf(Key.VOL_DOWN, null, Key.CH_DOWN),
            listOf(Key.D1, Key.D2, Key.D3),
            listOf(Key.D4, Key.D5, Key.D6),
            listOf(Key.D7, Key.D8, Key.D9),
            listOf(null, Key.D0, null),
        )
        rows.forEach { row ->
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { key ->
                val lp = LinearLayout.LayoutParams(0, dp(60), 1f).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }
                if (key == null) {
                    line.addView(View(this), lp)
                } else {
                    val btn = MaterialButton(this)
                    btn.text = key.label
                    btn.textSize = if (key.label.length > 3) 14f else 20f
                    btn.insetTop = 0; btn.insetBottom = 0
                    btn.backgroundTintList = ColorStateList.valueOf(if (key == Key.POWER) 0xFFD9443B.toInt() else 0xFF26324A.toInt())
                    btn.setTextColor(0xFFF2F4F8.toInt())
                    btn.isEnabled = set.keys.containsKey(key)
                    if (!btn.isEnabled) btn.alpha = 0.3f
                    btn.setOnClickListener { send(set, key, btn) }
                    line.addView(btn, lp)
                }
            }
            b.keys.addView(line)
        }
        show(b.paneRemote)
    }

    private fun send(set: CodeSet, key: Key, view: View) {
        val code = set.keys[key] ?: return
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        try {
            ir.send(set.protocol, set.address, code)
        } catch (e: Exception) {
            Toast.makeText(this, "ИК: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
