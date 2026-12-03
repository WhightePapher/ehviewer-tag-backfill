package com.whightepapher.ehlocal

import android.app.Application

class EhlocalApp : Application() {
    val repository: com.whightepapher.ehlocal.data.LibraryRepository by lazy { com.whightepapher.ehlocal.data.LibraryRepository(this) }
}
