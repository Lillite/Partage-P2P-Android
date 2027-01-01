package fr.lillite.partage.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** RS-149: ticking the harvested servers (empty = every server). */
class HarvestServersToggleTest {
    private val all = listOf("a:1", "b:2", "c:3")

    @Test fun rs149UntickingOneOfAllKeepsTheOthers() {
        assertEquals(listOf("a:1", "c:3"), harvestServersToggle(emptyList(), "b:2", all))
    }

    @Test fun rs149TickingTheLastMissingGivesAllAgain() {
        assertEquals(emptyList<String>(), harvestServersToggle(listOf("a:1", "c:3"), "b:2", all))
    }

    @Test fun rs149TheLastTickedServerStaysTicked() {
        assertEquals(listOf("a:1"), harvestServersToggle(listOf("a:1"), "a:1", all))
    }

    @Test fun rs149ServersGoneFromTheListAreForgotten() {
        assertEquals(listOf("a:1", "b:2"), harvestServersToggle(listOf("a:1", "gone:9"), "b:2", all))
    }

    @Test fun rs149WhenNoChosenServerIsLeftEveryServerCountsAsTicked() {
        assertEquals(listOf("a:1", "c:3"), harvestServersToggle(listOf("gone:9"), "b:2", all))
    }
}
