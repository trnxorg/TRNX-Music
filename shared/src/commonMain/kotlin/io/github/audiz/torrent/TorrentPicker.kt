package io.github.audiz.torrent

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class TorrentPicker(
    private val scope: CoroutineScope,
    private val storage: () -> String,
    private val contents: suspend (String) -> List<TorrentAudioFile>? = { torrentContents(it) },
    private val download: suspend (String, String, TorrentAudioFile, Set<Int>) -> Boolean = { uri, root, file, batch ->
        torrentDownloadToLibrary(uri, file.name, "", root, file, batch)
    },
    private val onLoginRequired: () -> Unit = {},
    private val onSaved: (String, String, String, TorrentAudioFile) -> Unit,
) {
    sealed interface State {
        data object Loading : State
        data class Choosing(val files: List<TorrentAudioFile>) : State
        data class Saving(val number: Int, val total: Int, val file: TorrentAudioFile, val hash: String) : State
        data class Finished(val message: String) : State
    }

    var state by mutableStateOf<State?>(null)
        private set
    private var task: Job? = null
    private var magnet = ""
    var title = ""
        private set
    var wantedSong = ""
        private set

    fun close() {
        task?.cancel()
        task = null
        state = null
    }

    fun open(uri: String, label: String, song: String = "", resolve: suspend () -> String = { uri }) {
        if (state != null) return
        title = label
        wantedSong = song
        state = State.Loading
        task = scope.launch {
            try {
                val resolved = resolve()
                if (!isActive) return@launch
                magnet = resolved
                val files = contents(resolved)
                if (!isActive) return@launch
                state = when {
                    files == null -> State.Finished("Выбор файлов доступен в версии для Android")
                    files.isEmpty() -> State.Finished("В раздаче нет поддерживаемых аудиофайлов")
                    else -> State.Choosing(files)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: TrackerLoginRequired) {
                if (isActive) {
                    state = null
                    onLoginRequired()
                }
            } catch (e: Exception) {
                if (isActive) state = State.Finished(e.message ?: "Не удалось получить список файлов")
            }
        }
    }

    fun save(indices: Set<Int>) {
        val files = (state as? State.Choosing)?.files?.filter { it.index in indices } ?: return
        if (files.isEmpty()) return
        val root = storage()
        val uri = magnet
        val hash = torrentHash(uri)
            ?: return
        task = scope.launch {
            val errors = mutableListOf<String>()
            val batch = files.mapTo(mutableSetOf()) { it.index }
            for ((position, file) in files.withIndex()) {
                state = State.Saving(position + 1, files.size, file, hash)
                try {
                    check(download(uri, root, file, batch)) { "Не удалось получить файл от пиров" }
                    if (!isActive) return@launch
                    onSaved(uri, "torrent:$hash:${file.index}", root, file)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errors += "${file.name} — ${e.message ?: "ошибка записи"}"
                }
            }
            state = State.Finished("Сохранено ${files.size - errors.size} из ${files.size}" +
                (errors.firstOrNull()?.let { "\n$it" } ?: "\n$root/Torrent"))
        }
    }
}
