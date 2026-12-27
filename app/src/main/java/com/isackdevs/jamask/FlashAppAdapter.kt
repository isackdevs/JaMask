package com.isackdevs.jamask

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.isackdevs.jamask.databinding.ItemFlashAppBinding

class FlashAppAdapter(
    private val onAppToggled: (packageName: String, checked: Boolean) -> Unit
) : RecyclerView.Adapter<FlashAppAdapter.FlashAppViewHolder>() {

    private var items: List<AppInfo> = emptyList()
    private var selectedPackages: Set<String> = emptySet()
    private var allAppsMode: Boolean = true

    fun submit(list: List<AppInfo>, selected: Set<String>, flashAllApps: Boolean) {
        items = list
        selectedPackages = selected
        allAppsMode = flashAllApps
        notifyDataSetChanged()
    }

    fun updateSelectionState(selected: Set<String>, flashAllApps: Boolean) {
        selectedPackages = selected
        allAppsMode = flashAllApps
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FlashAppViewHolder {
        val binding = ItemFlashAppBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return FlashAppViewHolder(binding)
    }

    override fun onBindViewHolder(holder: FlashAppViewHolder, position: Int) {
        holder.bind(items[position], selectedPackages, allAppsMode, onAppToggled)
    }

    override fun getItemCount(): Int = items.size

    class FlashAppViewHolder(
        private val binding: ItemFlashAppBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            app: AppInfo,
            selectedPackages: Set<String>,
            allAppsMode: Boolean,
            onAppToggled: (packageName: String, checked: Boolean) -> Unit
        ) {
            binding.tvFlashAppName.text = app.appName
            if (app.icon != null) {
                binding.ivFlashAppIcon.setImageDrawable(app.icon)
            } else {
                binding.ivFlashAppIcon.setImageResource(R.mipmap.ic_launcher_round)
            }

            binding.cbFlashApp.setOnCheckedChangeListener(null)
            if (allAppsMode) {
                binding.cbFlashApp.isChecked = true
                binding.cbFlashApp.isEnabled = false
                binding.root.alpha = 0.52f
                binding.root.isClickable = false
                binding.root.setOnClickListener(null)
            } else {
                val isChecked = selectedPackages.contains(app.packageName)
                binding.cbFlashApp.isChecked = isChecked
                binding.cbFlashApp.isEnabled = true
                binding.root.alpha = 1f
                binding.root.isClickable = true
                binding.cbFlashApp.setOnCheckedChangeListener { _, checked ->
                    onAppToggled(app.packageName, checked)
                }
                binding.root.setOnClickListener {
                    binding.cbFlashApp.isChecked = !binding.cbFlashApp.isChecked
                }
            }
        }
    }
}
