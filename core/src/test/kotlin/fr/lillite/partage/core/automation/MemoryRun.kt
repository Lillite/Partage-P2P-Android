package fr.lillite.partage.core.automation

/** Runs [main] in a Java of its own with [mib] MiB of memory; returns the last line it wrote. */
internal fun memoryRun(mib: Int, main: Class<*>, vararg args: String): String {
    val java = java.io.File(System.getProperty("java.home"), "bin/java").path
    val run = ProcessBuilder(listOf(java, "-Xmx${mib}m", "-cp", System.getProperty("java.class.path"), main.name) + args).redirectErrorStream(true).start()
    return run.inputStream.bufferedReader().readLines().also { run.waitFor() }.lastOrNull().orEmpty()
}
