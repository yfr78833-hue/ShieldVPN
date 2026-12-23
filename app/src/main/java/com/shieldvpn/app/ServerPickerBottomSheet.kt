package com.shieldvpn.app

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.launch

class ServerPickerBottomSheet(
    private val serversUrl: String,
    private val onServerSelected: (VpnServer) -> Unit
) : BottomSheetDialogFragment() {

    private var allServers: List<VpnServer> = emptyList()
    private var currentFilter = 0
    private lateinit var adapter: ServerAdapter
    private lateinit var progressBar: ProgressBar

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.bottom_sheet_servers, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        progressBar = view.findViewById(R.id.progressServers)
        val rv = view.findViewById<RecyclerView>(R.id.rvServers)
        val tabs = view.findViewById<TabLayout>(R.id.tabServerFilter)
        val btnRefresh = view.findViewById<TextView>(R.id.btnRefreshServers)

        adapter = ServerAdapter { server ->
            onServerSelected(server)
            dismiss()
        }
        rv.layoutManager = LinearLayoutManager(requireContext())
        rv.adapter = adapter

        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                currentFilter = tab.position
                applyFilter()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        btnRefresh.setOnClickListener { loadServers() }
        loadServers()
    }

    private fun loadServers() {
        progressBar.visibility = View.VISIBLE
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                allServers = ServerRepository.fetchServers(serversUrl)
                applyFilter()
                allServers.forEach { server ->
                    launch {
                        server.pingMs = ServerRepository.measurePing(server.pingHost)
                        applyFilter()
                    }
                }
            } catch (e: Exception) {
                Toast.makeText(
                    requireContext(),
                    "تعذّر جلب السيرفرات: ${e.localizedMessage}",
                    Toast.LENGTH_SHORT
                ).show()
            } finally {
                progressBar.visibility = View.GONE
            }
        }
    }

    private fun applyFilter() {
        val filtered = when (currentFilter) {
            1 -> allServers.filter { !it.isVip }
            2 -> allServers.filter { it.isVip }
            else -> allServers
        }
        adapter.submitList(filtered)
    }

    private class ServerAdapter(
        private val onClick: (VpnServer) -> Unit
    ) : RecyclerView.Adapter<ServerAdapter.VH>() {

        private var items: List<VpnServer> = emptyList()

        fun submitList(newItems: List<VpnServer>) {
            items = newItems
            notifyDataSetChanged()
        }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val flag: TextView = v.findViewById(R.id.tvItemFlag)
            val name: TextView = v.findViewById(R.id.tvItemName)
            val badge: TextView = v.findViewById(R.id.tvItemBadge)
            val ping: TextView = v.findViewById(R.id.tvItemPing)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_server, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val s = items[position]
            val ctx = holder.itemView.context
            holder.flag.text = s.flag
            holder.name.text = s.name
            holder.badge.text = if (s.isVip) "VIP 👑" else "FREE"
            holder.badge.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (s.isVip) R.color.status_connecting else R.color.status_connected
                )
            )
            if (s.pingMs >= 0) {
                holder.ping.text = "${s.pingMs} ms"
                holder.ping.setTextColor(ContextCompat.getColor(ctx, R.color.status_connected))
            } else {
                holder.ping.text = "-- ms"
                holder.ping.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            }
            holder.itemView.setOnClickListener { onClick(s) }
        }

        override fun getItemCount(): Int = items.size
    }
}
