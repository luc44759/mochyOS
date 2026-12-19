// hands the lyrics and song-facts lookups the modules the app graph lets them use, in the graph's order; an unplugged slot gets none

package com.mochyy.mochymusic.modules.graph

import com.mochyy.mochymusic.lyrics.LyricsProviderRegistry
import com.mochyy.mochymusic.lyrics.ModuleLyricsProvider
import com.mochyy.mochymusic.lyrics.PackLyricsProvider
import com.mochyy.mochymusic.module.LyricsModule
import com.mochyy.mochymusic.module.MetadataModule
import com.mochyy.mochymusic.module.ModuleFeature
import com.mochyy.mochymusic.module.MultiLyricsModule
import com.mochyy.mochymusic.module.bridge.BridgedModule
import com.mochyy.mochymusic.modules.ModuleEntry
import com.mochyy.mochymusic.modules.ModuleMetadata

object RoutePublisher {

    // mochy is local-only: the catalog, cover, canvas and integration backends are gone, so only lyrics and song facts get modules
    fun publish(list: List<ModuleEntry>, plan: RoutePlan) {
        val active = list.filter { it.active }
        publishLyrics(active, plan)
        val info = plan.arrange(Slot.Info, active.filter { SlotCandidates.isInfo(it.module) }) { it.id }
        ModuleMetadata.sources = info.filter { it.adds(ModuleFeature.Metadata) }.mapNotNull { it.module as? MetadataModule }
    }

    private fun publishLyrics(active: List<ModuleEntry>, plan: RoutePlan) {
        if (!plan.isLive(Slot.Lyrics)) {
            LyricsProviderRegistry.setModuleProviders(emptyList(), emptyList())
            return
        }
        val withLyrics = active.filter { it.adds(ModuleFeature.Lyrics) }
        val single = withLyrics.mapNotNull { entry ->
            when (val m = entry.module) {
                is BridgedModule -> if (!m.supportsMultiLyrics) ModuleLyricsProvider(m) else null
                is MultiLyricsModule -> null
                is LyricsModule -> ModuleLyricsProvider(m)
                else -> null
            }
        }
        val pack = active.flatMap { entry ->
            val multi: MultiLyricsModule = when (val m = entry.module) {
                is BridgedModule -> m.takeIf { it.supportsMultiLyrics }
                is MultiLyricsModule -> m
                else -> null
            } ?: return@flatMap emptyList()
            multi.lyricsProviders.map { desc -> PackLyricsProvider(multi, desc) }
        }
        // paused sources stay listed so the lyrics sheet can show and unpause them; the lyrics helper skips them
        LyricsProviderRegistry.setModuleProviders(single, pack)
    }
}
