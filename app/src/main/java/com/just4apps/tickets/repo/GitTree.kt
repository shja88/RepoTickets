package com.just4apps.tickets.repo

import com.just4apps.tickets.data.GitObject
import com.just4apps.tickets.data.TreeEntry

/**
 * A folder as Git sees it. Its ID is made from everything in it, so a folder with the same ID doesn't have to be loaded
 * again. The app works out the ID itself after its own changes.
 *
 * [files] also has the folders that the app doesn't look into.
 */
class GitTree(val files: Map<String, TreeEntry>, val folders: Map<String, GitTree>, knownSha: String? = null) {
    val sha: String by lazy { knownSha ?: toObject().sha }

    /** The ID of a file, or null if it doesn't exist */
    fun find(path: String): String? {
        val name = path.substringBefore('/')
        return if (name == path) files[name]?.sha else folders[name]?.find(path.substringAfter('/'))
    }

    /** A folder in this one or below, or null if it doesn't exist */
    fun folder(path: String): GitTree? = path.split('/').fold(this as GitTree?) { tree, name -> tree?.folders?.get(name) }

    /** All files in this folder and below by path, without the folders the app doesn't look into */
    fun allFiles(prefix: String = ""): Map<String, String> = buildMap {
        for ((name, file) in files) if (!file.isFolder) put(prefix + name, file.sha)
        for ((name, folder) in folders) putAll(folder.allFiles("$prefix$name/"))
    }

    /** Adds or replaces files. [changes] maps paths to the IDs of the new contents. */
    fun with(changes: Map<String, String>): GitTree {
        val (here, below) = changes.entries.partition { '/' !in it.key }
        val deeper = below.groupBy({ it.key.substringBefore('/') }, { it.key.substringAfter('/') to it.value })
        return GitTree(
            files - deeper.keys + here.associate { (name, sha) ->
                // a link becomes a file, but a file that can be executed stays one
                name to TreeEntry(name, files[name]?.mode?.takeIf { it.startsWith("100") } ?: TreeEntry.FILE_MODE, sha)
            },
            folders - here.map { it.key }.toSet() + deeper.mapValues { (name, inside) -> (folders[name] ?: EMPTY).with(inside.toMap()) },
        )
    }

    /** As Git stores it, which sorts by bytes, and folders as if their name ended with a slash */
    fun toObject() = GitObject.tree(
        (files.map { (name, file) -> file.copy(path = name) } + folders.map { (name, folder) -> TreeEntry(name, TreeEntry.FOLDER_MODE, folder.sha) })
            .sortedWith { a, b -> compareBytes(sortKey(a), sortKey(b)) }
    )

    /** What Git has to be told about this folder and those below, if it already knows [old] */
    fun changedSince(old: GitTree?): List<GitObject> =
        if (sha == old?.sha) emptyList() else folders.flatMap { (name, folder) -> folder.changedSince(old?.folders?.get(name)) } + toObject()

    /** The IDs of the contents of the files in this folder and below whose path [isUsed]. [path] is the one of this folder. */
    fun contentIds(path: String, isUsed: (String) -> Boolean): Set<String> =
        files.filter { (name, file) -> !file.isFolder && !file.isSubmodule && isUsed("$path/$name") }.map { it.value.sha }.toSet() +
            folders.flatMap { (name, folder) -> folder.contentIds("$path/$name", isUsed) }

    /** This folder and all below */
    fun andBelow(): List<GitTree> = listOf(this) + folders.values.flatMap { it.andBelow() }

    companion object {
        val EMPTY = GitTree(emptyMap(), emptyMap())

        /** [entries] have paths, which can be in folders */
        fun of(entries: List<TreeEntry>, knownSha: String? = null): GitTree {
            val (here, below) = entries.partition { '/' !in it.path }
            return GitTree(
                here.associateBy { it.path },
                below.groupBy({ it.path.substringBefore('/') }, { it.copy(path = it.path.substringAfter('/')) }).mapValues { of(it.value) },
                knownSha,
            )
        }

        private fun sortKey(entry: TreeEntry) = if (entry.isFolder) entry.nameBytes() + '/'.code.toByte() else entry.nameBytes()

        private fun compareBytes(a: ByteArray, b: ByteArray): Int {
            for (i in 0 until minOf(a.size, b.size)) if (a[i] != b[i]) return a[i].toUByte().compareTo(b[i].toUByte())
            return a.size - b.size
        }
    }
}
