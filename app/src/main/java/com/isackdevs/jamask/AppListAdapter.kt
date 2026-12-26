package com.isackdevs.jamask

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.isackdevs.jamask.databinding.ItemAppBinding

class AppListAdapter(
    private val onToggleChanged: (AppInfo, Boolean) -> Unit,
    private val onPickSoundClicked: (AppInfo) -> Unit,
    private val onClearSoundClicked: (AppInfo) -> Unit
) : ListAdapter<AppInfo, AppListAdapter.AppViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val binding = ItemAppBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return AppViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class AppViewHolder(
        private val binding: ItemAppBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: AppInfo) {
            val context = binding.root.context
            binding.tvAppName.text = item.appName
            if (item.icon != null) {
                binding.ivAppIcon.setImageDrawable(item.icon)
            } else {
                binding.ivAppIcon.setImageResource(R.mipmap.ic_launcher)
            }

            if (!item.soundName.isNullOrBlank()) {
                binding.tvSoundName.text = item.soundName
                binding.btnClearSound.visibility = View.VISIBLE
            } else {
                binding.tvSoundName.text = context.getString(R.string.default_sound)
                binding.btnClearSound.visibility = View.GONE
            }

            binding.switchEnabled.contentDescription =
                context.getString(R.string.toggle_app_desc, item.appName)
            binding.switchEnabled.setOnCheckedChangeListener(null)
            binding.switchEnabled.isChecked = item.isEnabled
            binding.switchEnabled.setOnCheckedChangeListener { _, isChecked ->
                onToggleChanged(item, isChecked)
            }

            binding.btnPickSound.setOnClickListener {
                onPickSoundClicked(item)
            }

            binding.btnClearSound.setOnClickListener {
                onClearSoundClicked(item)
            }
        }
    }

    companion object {
        private val DiffCallback = object : DiffUtil.ItemCallback<AppInfo>() {
            override fun areItemsTheSame(oldItem: AppInfo, newItem: AppInfo): Boolean =
                oldItem.packageName == newItem.packageName

            override fun areContentsTheSame(oldItem: AppInfo, newItem: AppInfo): Boolean =
                oldItem.packageName == newItem.packageName &&
                    oldItem.appName == newItem.appName &&
                    oldItem.isEnabled == newItem.isEnabled &&
                    oldItem.soundUri == newItem.soundUri &&
                    oldItem.soundName == newItem.soundName
        }
    }
}
