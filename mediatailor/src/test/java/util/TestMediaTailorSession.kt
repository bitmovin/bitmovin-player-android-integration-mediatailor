package util

import com.bitmovin.player.integration.mediatailor.MediaTailorSession
import com.bitmovin.player.integration.mediatailor.UndecodableAdVerifications
import com.bitmovin.player.integration.mediatailor.api.MediaTailorAdBreak
import com.bitmovin.player.integration.mediatailor.api.MediaTailorSessionConfig
import com.bitmovin.player.integration.mediatailor.api.SessionInitializationResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

internal class TestMediaTailorSession(
    override val isInitialized: Boolean = true,
    override val adBreaks: StateFlow<List<MediaTailorAdBreak>>,
    override val undecodableAdVerifications: Flow<UndecodableAdVerifications> = emptyFlow(),
) : MediaTailorSession {
    override suspend fun initialize(sessionConfig: MediaTailorSessionConfig): SessionInitializationResult {
        TODO("Not yet implemented")
    }

    override fun dispose() {
        TODO("Not yet implemented")
    }
}
