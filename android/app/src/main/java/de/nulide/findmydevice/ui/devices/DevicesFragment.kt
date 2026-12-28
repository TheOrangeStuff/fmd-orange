package de.nulide.findmydevice.ui.devices

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.ViewModelProvider
import de.nulide.findmydevice.ui.TaggedFragment
import de.nulide.findmydevice.ui.settings.AddAccountActivity
import de.nulide.findmydevice.ui.theme.AppTheme

class DevicesFragment : TaggedFragment() {

    private val viewModel by lazy { ViewModelProvider(this)[DevicesViewModel::class.java] }

    override fun getStaticTag(): String = "DevicesFragment"

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            AppTheme {
                DevicesScreen(viewModel, onSetUpServer = {
                    startActivity(Intent(requireContext(), AddAccountActivity::class.java))
                })
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshAll()
    }
}
