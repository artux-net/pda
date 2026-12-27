package net.artux.pda.repositories.offline

import com.google.gson.Gson
import net.artux.pdanetwork.model.ItemsContainer
import net.artux.pdanetwork.model.StoryData
import net.artux.pdanetwork.model.StoryDto
import net.artux.pdanetwork.model.WeaponDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Runs the offline command engine against the real bundled prologue content,
 * verifying both the ActionService-mirroring command semantics and that the
 * shipped JSON parses into the swagger models.
 */
class OfflineCommandEngineTest {

    private lateinit var gson: Gson
    private lateinit var story: StoryDto
    private lateinit var catalog: ItemsContainer
    private lateinit var engine: OfflineCommandEngine

    @Before
    fun setUp() {
        gson = Gson()
        val assetsDir = File("src/main/assets/offline")
        story = gson.fromJson(
            File(assetsDir, "story_prologue_ru.json").reader(),
            StoryDto::class.java
        )
        catalog = gson.fromJson(
            File(assetsDir, "items.json").reader(),
            ItemsContainer::class.java
        )
        engine = OfflineCommandEngine(story, catalog, gson)
    }

    @Test
    fun `bundled prologue parses into full story with chapters stages and maps`() {
        assertEquals(1L, story.id)
        assertEquals(4, story.chapters.size)
        assertTrue("Prologue must use all four bundled maps", story.maps.size >= 4)
        val totalStages = story.chapters.values.sumOf { it.stages.size }
        assertTrue("Prologue looks truncated", totalStages > 40)
        for (chapter in story.chapters.values) {
            for (stage in chapter.stages.values) {
                assertNotNull("Stage without id: chapter ${chapter.id}", stage.id)
                assertTrue(
                    "Stage ${stage.id} type ${stage.typeStage} refers to missing map",
                    stage.typeStage != 4 || story.maps.containsKey(stage.data?.get("map"))
                )
            }
        }
    }

    @Test
    fun `catalog covers every baseId the prologue adds`() {
        val used = HashSet<Int>()
        for (chapter in story.chapters.values) {
            for (stage in chapter.stages.values) {
                for (value in stage.actions?.get("add").orEmpty()) {
                    val id = value.split(":")[0]
                    if (id.matches("[0-9]+".toRegex())) used.add(id.toInt())
                }
            }
        }
        val available = HashSet<Int>()
        for (item in catalog.weapons.orEmpty()) available.add(item.baseId)
        for (item in catalog.armors.orEmpty()) available.add(item.baseId)
        for (item in catalog.bullets.orEmpty()) available.add(item.baseId)
        for (item in catalog.usual.orEmpty()) available.add(item.baseId)
        for (item in catalog.medicines.orEmpty()) available.add(item.baseId)
        for (item in catalog.detectors.orEmpty()) available.add(item.baseId)
        for (item in catalog.artifacts.orEmpty()) available.add(item.baseId)
        val missing = used - available
        assertTrue("Catalog is missing baseIds: $missing", missing.isEmpty())
    }

    @Test
    fun `money adds and floors at zero like the backend`() {
        val state = seededState()
        engine.operateActions(mapOf("money" to listOf("1200")), state)
        assertEquals(1700, state.money)
        engine.operateActions(mapOf("money" to listOf("-500")), state)
        assertEquals(1200, state.money)
        engine.operateActions(mapOf("money" to listOf("-9999")), state)
        assertEquals(0, state.money)
    }

    @Test
    fun `xp adds and floors at zero like the backend`() {
        val state = seededState()
        engine.operateActions(mapOf("xp" to listOf("15")), state)
        assertEquals(15, state.xp)
        engine.operateActions(mapOf("xp" to listOf("-2")), state)
        assertEquals(13, state.xp)
        engine.operateActions(mapOf("xp" to listOf("-100")), state)
        assertEquals(0, state.xp)
    }

    @Test
    fun `add creates item stacks and merges countable by baseId`() {
        val state = seededState()
        engine.operateActions(mapOf("add" to listOf("29:24")), state)
        engine.operateActions(mapOf("add" to listOf("29:8")), state)
        assertEquals(1, state.bullets.size)
        assertEquals(32, state.bullets[0].quantity)
        assertEquals("Патроны 9x18 ПМ", state.bullets[0].title)
    }

    @Test
    fun `non countable weapon auto equips and keeps catalog stats`() {
        val state = seededState()
        engine.operateActions(mapOf("add" to listOf("0:1")), state)
        assertEquals(1, state.weapons.size)
        val pistol = state.weapons[0] as WeaponDto
        assertEquals("ПМ", pistol.title)
        assertEquals(Integer.valueOf(29), pistol.bulletId)
        assertTrue(pistol.isEquipped())
        assertEquals(Integer.valueOf(8), pistol.bulletQuantity)
    }

    @Test
    fun `remove deletes item by baseId respecting quantity`() {
        val state = seededState()
        engine.operateActions(mapOf("add" to listOf("29:24", "31:16")), state)
        engine.operateActions(mapOf("remove" to listOf("29:30")), state)
        assertTrue("bullet stack must be gone after removing more than owned", state.bullets.isEmpty())
        assertEquals(1, state.medicines.size)
    }

    @Test
    fun `remove clears parameter by key`() {
        val state = seededState()
        engine.operateActions(mapOf("add" to listOf("Задание - Идти к Еврею (Пролог, Глава 1)")), state)
        engine.operateActions(mapOf("remove" to listOf("Задание - Идти к Еврею (Пролог, Глава 1)")), state)
        assertEquals(0, state.parameters.size)
    }

    @Test
    fun `state command advances progress and applies new stage actions recursively`() {
        val state = seededState()
        val target = story.chapters.values
            .flatMap { chapter -> chapter.stages.values.map { chapter.id to it } }
            .firstOrNull { !it.second.actions?.get("money").isNullOrEmpty() }
        assertNotNull("No prologue stage with money actions found", target)
        val chapterId = target!!.first
        val stage = target.second
        val expectedDelta = stage.actions["money"].orEmpty().sumOf { it.toInt() }

        engine.operateActions(mapOf("state" to listOf("1:$chapterId:${stage.id}")), state)

        assertEquals(Integer.valueOf(chapterId.toInt()), state.storyStates[0].chapterId)
        assertEquals(Integer.valueOf(stage.id.toInt()), state.storyStates[0].stageId)
        assertEquals((500 + expectedDelta).coerceAtLeast(0), state.money)
    }

    @Test
    fun `finish story marks progress over and stops current`() {
        val state = seededState()
        state.storyStates.add(
            net.artux.pdanetwork.model.StoryStateDto().apply {
                setCurrent(true)
                storyId = 1
            }
        )
        engine.operateActions(mapOf("finishStory" to listOf()), state)
        assertTrue(state.storyStates[0].isOver())
        assertFalse(state.storyStates[0].isCurrent())
    }

    @Test
    fun `reset with items wipes inventory but keeps money`() {
        val state = seededState()
        engine.operateActions(mapOf("add" to listOf("0:1", "29:24")), state)
        engine.operateActions(mapOf("reset" to listOf("items")), state)
        assertEquals(0, state.weapons.size)
        assertEquals(0, state.bullets.size)
        assertEquals(500, state.money)
    }

    @Test
    fun `relations add and subtract across gangs`() {
        val state = seededState()
        engine.operateActions(
            mapOf(
                "+" to listOf("relation_2:200"),
                "-" to listOf("relation_2:60", "relation_6:100")
            ),
            state
        )
        assertEquals(140, state.relations.military.toInt())
        assertEquals(-100, state.relations.mercenaries.toInt())
    }

    @Test
    fun `full first chapter walkthrough applies prologue economy`() {
        val state = seededState()
        val firstChapter = requireNotNull(story.chapters["0"])
        val stages = firstChapter.stages.values.sortedBy { it.id }
        for (stage in stages) {
            engine.operateActions(mapOf("state" to listOf("1:0:${stage.id}")), state)
            assertTrue("money must never go negative", state.money >= 0)
            assertEquals(Integer.valueOf(stage.id.toInt()), state.storyStates[0].stageId)
        }
    }

    private fun seededState(): StoryData = StoryData().apply {
        money = 500
        xp = 0
        parameters = ArrayList()
        storyStates = ArrayList()
        armors = ArrayList()
        artifacts = ArrayList()
        detectors = ArrayList()
        medicines = ArrayList()
        weapons = ArrayList()
        bullets = ArrayList()
        items = ArrayList()
    }
}
