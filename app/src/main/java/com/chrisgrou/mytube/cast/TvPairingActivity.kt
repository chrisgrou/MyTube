package com.chrisgrou.mytube.cast

import android.os.Bundle
import android.text.InputFilter
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.chrisgrou.mytube.Prefs
import com.chrisgrou.mytube.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Asks for the code a TV is showing and adds that TV to those to choose from.
 * Finishes with RESULT_OK if it was found.
 */
class TvPairingActivity : AppCompatActivity() {

    private lateinit var editCode: EditText
    private lateinit var containerCells: ViewGroup
    private lateinit var textError: TextView
    private lateinit var buttonPair: Button
    private var pairing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tv_pairing)
        editCode = findViewById(R.id.editTvCode)
        containerCells = findViewById(R.id.containerCodeCells)
        textError = findViewById(R.id.textPairError)
        buttonPair = findViewById(R.id.buttonPair)

        findViewById<View>(R.id.buttonClose).setOnClickListener { finish() }
        buttonPair.setOnClickListener { pair() }

        // Digits only first, so that pasting "123 456 789 012" isn't cut short.
        editCode.filters = arrayOf(
            InputFilter { source, start, end, _, _, _ -> source.substring(start, end).filter(Char::isDigit) },
            InputFilter.LengthFilter(CODE_LENGTH),
        )
        editCode.doAfterTextChanged {
            textError.isVisible = false
            // The cells only show an end to type at, so keep the cursor there.
            editCode.setSelection(editCode.length())
            showCode()
        }
        editCode.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE && buttonPair.isEnabled) pair()
            true
        }
        editCode.requestFocus()
        showCode()
    }

    private fun showCode() {
        val code = editCode.text.toString()
        containerCells.children.forEachIndexed { index, cell ->
            val digits = code.drop(index * CELL_LENGTH).take(CELL_LENGTH)
            (cell as TextView).text = SpannableStringBuilder(digits.padEnd(CELL_LENGTH, '_')).apply {
                setSpan(ForegroundColorSpan(getColor(R.color.code_blank)), digits.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            cell.isSelected = index == (code.length / CELL_LENGTH)
        }
        buttonPair.isEnabled = code.length == CODE_LENGTH && !pairing
        buttonPair.setText(if (pairing) R.string.tv_pair_connecting else R.string.tv_pair_action)
    }

    private fun setPairing(value: Boolean) {
        pairing = value
        editCode.isEnabled = !value
        showCode()
    }

    private fun pair() {
        val code = editCode.text.toString()
        textError.isVisible = false
        setPairing(true)
        lifecycleScope.launch {
            val error = try {
                val tv = withContext(Dispatchers.IO) { pairWithTv(code) }
                if (tv != null) {
                    Prefs(this@TvPairingActivity).useTv(tv)
                    setResult(RESULT_OK)
                    finish()
                    return@launch
                }
                R.string.tv_pair_wrong_code
            } catch (e: IOException) {
                R.string.tv_pair_failed
            }
            setPairing(false)
            editCode.requestFocus()
            textError.setText(error)
            textError.isVisible = true
        }
    }

    private companion object {
        const val CODE_LENGTH = 12
        const val CELL_LENGTH = 3
    }
}
