package app.aaps.plugins.main.di

import app.aaps.plugins.main.general.glucosealarm.GlucoseAlarmFragment
import dagger.Module
import dagger.android.ContributesAndroidInjector

@Module
@Suppress("unused")
abstract class GlucoseAlarmModule {

    @ContributesAndroidInjector abstract fun contributesGlucoseAlarmFragment(): GlucoseAlarmFragment
}
