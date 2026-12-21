package kr.ac.postech.egophone

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity

/**
 * First screen. The only decision here is who is being checked: myself, or my child with a
 * caregiver holding the phone. The choice is remembered and the person's own page opens.
 */
class WelcomeActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_welcome)
        findViewById<View>(R.id.cardSelf).setOnClickListener { open("self") }
        findViewById<View>(R.id.cardChild).setOnClickListener { open("child") }
    }

    private fun open(profile: String) {
        getSharedPreferences("egophone", MODE_PRIVATE).edit().putString("profile", profile).apply()
        startActivity(Intent(this, HomeActivity::class.java))
    }
}
