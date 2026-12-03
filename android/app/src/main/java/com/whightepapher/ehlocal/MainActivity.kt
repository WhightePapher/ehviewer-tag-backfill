package com.whightepapher.ehlocal

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.whightepapher.ehlocal.ui.EhlocalRoot
import com.whightepapher.ehlocal.ui.EhlocalTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            EhlocalTheme {
                EhlocalRoot()
            }
        }
    }
}
