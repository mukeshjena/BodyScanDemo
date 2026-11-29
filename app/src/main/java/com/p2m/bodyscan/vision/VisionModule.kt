package com.p2m.bodyscan.vision

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class VisionModule {
    @Binds
    @Singleton
    abstract fun bindVisionSource(impl: VisionEngine): VisionSource
}
