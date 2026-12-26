package es.codeoverdose.taskify.personal

import android.content.Context

internal object FlavorComposition {
    fun obtain(context: Context): PersonalRuntime {
        check(BuildConfig.PERSONAL_LIVE)
        return LiveComposition.obtain(context, BuildConfig.PERSONAL_CONFIGURATION)
    }
}
