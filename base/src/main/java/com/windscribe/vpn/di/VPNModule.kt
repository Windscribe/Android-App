package com.windscribe.vpn.di

import com.windscribe.common.tunnel.TunnelManager
import com.windscribe.vpn.apppreference.PreferencesHelper
import com.windscribe.vpn.autoconnection.AutoConnectionManager
import com.windscribe.vpn.backend.VpnBackendHolder
import com.windscribe.vpn.backend.tunnel.VpnServiceGate
import com.windscribe.vpn.backend.utils.ExcludedIpHolder
import com.windscribe.vpn.backend.utils.VPNProfileCreator
import com.windscribe.vpn.backend.utils.WindVpnController
import com.windscribe.vpn.localdatabase.LocalDbInterface
import com.windscribe.vpn.repository.AdvanceParameterRepository
import com.windscribe.vpn.repository.EmergencyConnectRepository
import com.windscribe.vpn.repository.HydraProfileRepository
import com.windscribe.vpn.repository.LocationRepository
import com.windscribe.vpn.repository.WgConfigRepository
import com.windscribe.vpn.state.ConnectionPolicyInputs
import com.windscribe.vpn.state.DeviceStateManager
import com.windscribe.vpn.state.VPNConnectionStateManager
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
class VPNModule {
    @Provides
    @Singleton
    fun provideWindVpnController(
        coroutineScope: CoroutineScope,
        vpnProfileCreator: VPNProfileCreator,
        autoConnectionManager: AutoConnectionManager,
        vpnConnectionStateManager: VPNConnectionStateManager,
        vpnBackendHolder: VpnBackendHolder,
        locationRepository: LocationRepository,
        wgConfigRepository: WgConfigRepository,
        advanceParameterRepository: Lazy<AdvanceParameterRepository>,
        emergencyConnectRepository: EmergencyConnectRepository,
        localDbInterface: LocalDbInterface,
        preferencesHelper: PreferencesHelper,
        deviceStateManager: DeviceStateManager,
        excludedIpHolder: ExcludedIpHolder,
        tunnelManager: Lazy<TunnelManager>,
        serviceGate: VpnServiceGate,
        policyInputs: ConnectionPolicyInputs,
        hydraProfileRepository: HydraProfileRepository,
    ): WindVpnController =
        WindVpnController(
            coroutineScope,
            preferencesHelper,
            vpnProfileCreator,
            vpnConnectionStateManager,
            vpnBackendHolder,
            locationRepository,
            wgConfigRepository,
            advanceParameterRepository,
            autoConnectionManager,
            emergencyConnectRepository,
            localDbInterface,
            deviceStateManager,
            excludedIpHolder,
            tunnelManager,
            serviceGate,
            policyInputs,
            hydraProfileRepository,
        )
}
