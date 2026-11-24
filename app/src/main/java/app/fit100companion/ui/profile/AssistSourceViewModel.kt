package app.fit100companion.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fit100companion.assist.AssistSourceLookup
import app.fit100companion.assist.AssistSourceUrl
import app.fit100companion.assist.SdkLookup
import app.fit100companion.data.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What became of the last attempt to set the GPS assist download address. */
sealed interface AssistSourceState {
    data object Idle : AssistSourceState
    data object Reading : AssistSourceState

    /** The address was saved, read from IDO's SDK or entered by hand. */
    data class Saved(val fromSdk: Boolean) : AssistSourceState

    /** Reading IDO's SDK failed as [result] says; the kept address is unchanged. */
    data class LookupFailed(val result: SdkLookup) : AssistSourceState

    /** The address entered by hand is not usable; the kept address is unchanged. */
    data object InvalidEntry : AssistSourceState
}

/**
 * Sets up the GPS assist download address: read on the user's tap from IDO's public SDK, or
 * entered by hand. A failure never changes the kept address.
 */
class AssistSourceViewModel(private val settings: AppSettings, private val lookup: AssistSourceLookup) : ViewModel() {
    val baseUrl: StateFlow<String?> = settings.assistBaseUrl

    private val mutable = MutableStateFlow<AssistSourceState>(AssistSourceState.Idle)
    val state: StateFlow<AssistSourceState> = mutable.asStateFlow()

    fun readFromSdk() {
        if (mutable.value == AssistSourceState.Reading) return
        mutable.value = AssistSourceState.Reading
        viewModelScope.launch {
            val result = try {
                lookup.lookup()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SdkLookup.Unreachable
            }
            mutable.value = if (result is SdkLookup.Found) {
                settings.setAssistBaseUrl(result.baseUrl)
                AssistSourceState.Saved(fromSdk = true)
            } else {
                AssistSourceState.LookupFailed(result)
            }
        }
    }

    /** Saves [text] when it is a usable address; returns whether it did. */
    fun enter(text: String): Boolean {
        if (mutable.value == AssistSourceState.Reading) return false
        val url = AssistSourceUrl.normalize(text)
        if (url == null) {
            mutable.value = AssistSourceState.InvalidEntry
            return false
        }
        settings.setAssistBaseUrl(url)
        mutable.value = AssistSourceState.Saved(fromSdk = false)
        return true
    }

    /** Clears the last message, as when the setup is closed. */
    fun dismiss() {
        if (mutable.value != AssistSourceState.Reading) mutable.value = AssistSourceState.Idle
    }
}
