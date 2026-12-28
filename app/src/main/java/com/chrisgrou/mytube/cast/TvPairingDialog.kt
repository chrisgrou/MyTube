package com.chrisgrou.mytube.cast

import android.app.AlertDialog
import android.view.LayoutInflater
import android.widget.EditText
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.chrisgrou.mytube.Prefs
import com.chrisgrou.mytube.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Asks for the code a TV is showing and stores that TV as the one to cast to. */
fun showTvPairingDialog(activity: AppCompatActivity, onPaired: () -> Unit) {
    val builder = AlertDialog.Builder(activity)
    val content = LayoutInflater.from(builder.context).inflate(R.layout.dialog_tv_code, null)
    val editCode = content.findViewById<EditText>(R.id.editTvCode)
    val dialog = builder
        .setTitle(R.string.tv_pair_title)
        .setMessage(R.string.tv_pair_instructions)
        .setView(content)
        .setPositiveButton(R.string.tv_pair_action, null)
        .setNegativeButton(android.R.string.cancel, null)
        .create()
    dialog.show()

    // Set after show(): a listener given to the builder would also close the dialog.
    val buttonPair = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
    buttonPair.setOnClickListener {
        val code = editCode.text.toString()
        if (code.isEmpty()) return@setOnClickListener
        buttonPair.isEnabled = false
        activity.lifecycleScope.launch {
            try {
                val tv = withContext(Dispatchers.IO) { pairWithTv(code) }
                if (tv != null) {
                    Prefs(activity).tv = tv
                    dialog.dismiss()
                    onPaired()
                } else {
                    editCode.error = activity.getString(R.string.tv_pair_wrong_code)
                }
            } catch (e: IOException) {
                editCode.error = activity.getString(R.string.tv_pair_failed)
            }
            buttonPair.isEnabled = true
        }
    }
}
