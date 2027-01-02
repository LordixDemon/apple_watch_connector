package dev.applewatchandroid.bridge;

import java.util.List;

/** IDS control-channel setup, plain/encrypted channel setup, and service lifecycle. */
final class IdsModernControlExchange {
    private final IdsModernSessionCoordinator coord;

    IdsModernControlExchange(IdsModernSessionCoordinator coord) {
        this.coord = coord;
    }

    IdsModernSessionCoordinator.Output startControl() {
        coord.requireUsable();        long active = activeControlConnection();
        if (active != 0 && coord.transport.isServiceActive(active)) {
            IdsModernSessionCoordinator.OutputBuilder output = new IdsModernSessionCoordinator.OutputBuilder();
            if (coord.control != null && coord.control.remoteHello() != null) {
                output.events.add(
                        IdsModernSessionCoordinator.SessionEvent.controlReady(
                                active,
                                coord.control.compatibility()));
            }
            return output.build();
        }
        if (coord.controlOpenRequested
                || coord.controlConnectionId != 0) {
            throw new IllegalStateException(
                    "IDS control connection was already started");
        }
        IdsModernSessionCoordinator.OutputBuilder output =
                new IdsModernSessionCoordinator.OutputBuilder();
        try (IdsServiceConnectorCoordinator.OpenResult opened =
                     coord.transport.openService(
                             coord.controlRoute())) {
            IdsModernSessionCoordinator.addPacket(
                    output,
                    opened.packet());
            coord.controlOpenRequested = true;
            coord.controlConnectionId = opened.connectionId;
            output.events.add(
                    IdsModernSessionCoordinator.SessionEvent.simple(
                            IdsModernSessionCoordinator.EventType.CONTROL_CONNECT_STARTED,
                            opened.connectionId,
                            IdsIpsecServiceRoute.CONTROL_SERVICE,
                            null));
            coord.drainDeferredPackets(
                    output);
            return output.build();
        } catch (RuntimeException failure) {
            output.close();
            throw failure;
        }
    }

    /**
     * Emits an initial type-6 Setup for one proven NanoRegistry lane.
     *
     * <p>After Hello the phone sends Setup on the control TCP and waits for
     * the peer ACK before SYNing Watch:61314. The 2.5s L2CAP poll must not
     * SYN early: live Watch then reverse-probes an unclaimed service-available
     * block, ACCEPTED lands late on a dead tuple, and ACL 0x13 follows.</p>
     */
    IdsModernSessionCoordinator.Output startInitialLane(
            String topic) {
        coord.requireUsable();
        coord.requireControlReady();
        NanoRegistryInitialIdsRoute lane =
                NanoRegistryInitialIdsRoute.forTopic(
                        topic);
        String service =
                lane.serviceConnectorName.encode();
        IdsModernSessionCoordinator.OutputBuilder output =
                new IdsModernSessionCoordinator.OutputBuilder();
        if (coord.dataByService.containsKey(
                service)) {
            IdsModernSessionCoordinator.DataState existing = coord.dataByService.get(service);
            if (existing != null && existing.connection != null) {
                output.events.add(
                        IdsModernSessionCoordinator.SessionEvent.simple(
                                IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED,
                                existing.connection.connectionId,
                                service,
                                null));
            }
            return output.build();
        }

        IdsEncryptedDataChannelSession setup =
                IdsEncryptedDataChannelSession.openOutgoing(
                        coord.setupPorts,
                        coord.ssrcs,
                        coord.random,
                        lane.serviceConnectorName);
        IdsModernSessionCoordinator.DataState state =
                new IdsModernSessionCoordinator.DataState(coord, 
                        service,
                        lane.ipsecRoute,
                        setup);
        IdsControlChannelCodec.SetupEncryptedChannelMessage message =
                null;
        byte[] frame = null;
        boolean transferred = false;
        try {
            message =
                    setup.startSetup();
            OrdinaryIkeAuth.DataClass dc =
                    lane.idsProtectionClass == IdsUtunConnectionName.PROTECTION_CLASS_D
                            ? OrdinaryIkeAuth.DataClass.CLASS_D
                            : OrdinaryIkeAuth.DataClass.CLASS_C;
            coord.transport.listenDataPort(
                    dc,
                    message.localPort);
            frame =
                    IdsControlChannelCodec.encodeFramed(
                            message);
            long active = activeControlConnection();
            if (active != 0 && coord.transport.isServiceActive(active)) {
                coord.sendApplication(
                        active,
                        frame,
                        output);
                output.events.add(
                        IdsModernSessionCoordinator.SessionEvent.simple(
                                IdsModernSessionCoordinator.EventType.DATA_SETUP_SENT,
                                active,
                                service,
                                topic));
            }
            coord.dataByService.put(
                    service,
                    state);
            // Remember the Setup so an inbound NWSC can still join. JOINED
            // is emitted only after SERVICE_ACCEPTED attaches a transport.
            coord.dataJoins.receiveSetup(
                    lane.serviceConnectorName);
            // iOS/watchOS: Setup first, then nw_service_connector_start_request.
            // Same-burst or poll-fallback SYN to 61314 races Watch's post-Hello
            // DirectMsgInfo and leaves the service-available block unclaimed.
            transferred = true;
            coord.drainDeferredPackets(
                    output);
            return output.build();
        } catch (RuntimeException failure) {
            output.close();
            throw coord.fail(
                    failure);
        } finally {
            if (message != null) {
                message.destroy();
            }
            IdsModernSessionCoordinator.wipe(
                    frame);
            if (!transferred) {
                state.close();
            }
        }
    }

    /**
     * Initiates an outbound type-2 ({@code SetupChannel}) setup for an opted-in dedicated
     * {@code RAW_STREAM} channel (such as {@code com.apple.private.alloy.appconduit.v2}).
     *
     * <p>Never pre-registers {@code dataJoins.receiveSetup} (avoiding double-setup deadlock)
     * and never calls {@code listenDataPort} on the randomized setup port (NWSC already
     * listens on 61314/61315). Never poisons the coordinator on recoverable errors.</p>
     */
    boolean openDedicatedRawStream(
            IdsServiceConnectorName connectorName,
            IdsModernSessionCoordinator.OutputBuilder output) {
        if (connectorName == null) {
            return false;
        }
        IdsEncryptedChannelPolicy.ChannelSpec spec =
                coord.encryptedChannelPolicy.match(connectorName);
        if (spec == null
                || spec.framingMode() != IdsEncryptedChannelPolicy.FramingMode.RAW_STREAM) {
            return false;
        }
        if (spec.requireControlReady()
                && (coord.control == null || !coord.control.remoteHelloReceived())) {
            return false;
        }
        long activeControl = activeControlConnection();
        if (activeControl == 0 || !coord.transport.isServiceActive(activeControl)) {
            return false;
        }
        String service = connectorName.encode();
        IdsModernSessionCoordinator.DataState existing = coord.dataByService.get(service);
        if (existing != null) {
            if (existing.stateClosed) {
                coord.dataByService.remove(service, existing);
            } else if (existing.isRawStream()) {
                if (existing.connection != null
                        && !existing.connection.transportGone
                        && coord.transport.isServiceActive(existing.connection.connectionId)) {
                    output.events.add(
                            IdsModernSessionCoordinator.SessionEvent.rawStream(
                                    IdsModernSessionCoordinator.EventType.RAW_STREAM_JOINED,
                                    existing.connection.connectionId,
                                    service,
                                    connectorName.service,
                                    null));
                }
                return true;
            } else {
                return false;
            }
        }
        IdsEncryptedDataChannelSession setup = null;
        IdsModernSessionCoordinator.DataState state = null;
        IdsControlChannelCodec.SetupChannelMessage message = null;
        byte[] frame = null;
        boolean transferred = false;
        try {
            setup = IdsEncryptedDataChannelSession.openPlainOutgoing(
                    coord.setupPorts,
                    coord.random,
                    connectorName,
                    spec.route());
            state = new IdsModernSessionCoordinator.DataState(
                    coord,
                    service,
                    spec.route(),
                    setup,
                    IdsEncryptedChannelPolicy.FramingMode.RAW_STREAM);
            setup = null;
            state.awaitIncomingConnector =
                    spec.direction() == IdsEncryptedChannelPolicy.ConnectorDirection.PASSIVE_AWAIT_PEER;
            message = state.setup.startPlainSetup();
            frame = IdsControlChannelCodec.encodeFramed(message);
            coord.sendApplication(activeControl, frame, output);
            coord.dataByService.put(service, state);
            output.events.add(
                    IdsModernSessionCoordinator.SessionEvent.simple(
                            IdsModernSessionCoordinator.EventType.DATA_SETUP_SENT,
                            activeControl,
                            service,
                            connectorName.service));
            transferred = true;
            return true;
        } catch (RuntimeException recoverable) {
            if (IdsModernSessionCoordinator.diagnosticLogger != null) {
                IdsModernSessionCoordinator.diagnosticLogger.accept(
                        "IDS DEDICATED RAW STREAM OPEN FAILED: service=" + connectorName.service
                                + " reason=" + recoverable.getClass().getSimpleName());
            }
            return false;
        } finally {
            if (message != null) {
                message.destroy();
            }
            IdsModernSessionCoordinator.wipe(frame);
            if (!transferred) {
                if (state != null) {
                    state.close();
                } else if (setup != null) {
                    setup.close();
                }
            }
        }
    }

    /**
     * Closes or aborts an opted-in dedicated {@code RAW_STREAM} channel, sending
     * {@code CloseChannelMessage} when control is active, aborting any pending outgoing NWSC
     * attempt when no transport joined yet, and emitting {@link IdsModernSessionCoordinator.EventType#RAW_STREAM_CLOSED}.
     */
    boolean closeDedicatedRawStream(
            String connectorService,
            boolean abort,
            IdsModernSessionCoordinator.OutputBuilder output) {
        if (connectorService == null || connectorService.isEmpty()) {
            return false;
        }
        IdsServiceConnectorName parsed;
        try {
            parsed = IdsServiceConnectorName.parseCanonical(connectorService);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        IdsModernSessionCoordinator.DataState state = coord.dataByService.get(connectorService);
        if (state == null || !state.isRawStream()) {
            IdsEncryptedChannelPolicy.ChannelSpec spec = coord.encryptedChannelPolicy.match(parsed);
            if (spec != null && spec.framingMode() == IdsEncryptedChannelPolicy.FramingMode.RAW_STREAM) {
                try (IdsServiceConnectorCoordinator.PacketBatch aborted =
                             coord.transport.abortDedicatedService(spec.route())) {
                    IdsModernSessionCoordinator.addPackets(output, aborted.packets());
                } catch (RuntimeException ignored) {
                }
            }
            return false;
        }
        coord.dataByService.remove(connectorService, state);
        long connId = state.connection != null ? state.connection.connectionId : 0L;
        String localGuid = null;
        String remoteGuid = null;
        if (!state.stateClosed) {
            try {
                localGuid = state.setup.localGuid();
                remoteGuid = state.setup.remoteGuid();
            } catch (RuntimeException ignored) {
            }
        }
        IdsIpsecServiceRoute route = state.route;
        coord.dataJoins.forgetSetup(parsed);

        long activeControl = activeControlConnection();
        if (activeControl != 0 && coord.transport.isServiceActive(activeControl) && localGuid != null) {
            IdsControlChannelCodec.CloseChannelMessage closeMsg =
                    new IdsControlChannelCodec.CloseChannelMessage(
                            localGuid,
                            remoteGuid != null ? remoteGuid : "",
                            parsed.account,
                            parsed.service,
                            parsed.name);
            byte[] closeFrame = null;
            try {
                closeFrame = IdsControlChannelCodec.encodeFramed(closeMsg);
                coord.sendApplication(activeControl, closeFrame, output);
            } catch (RuntimeException ignored) {
                // Best-effort CloseChannel must not fail teardown or poison the session.
            } finally {
                closeMsg.destroy();
                IdsModernSessionCoordinator.wipe(closeFrame);
            }
        }

        IdsModernSessionCoordinator.DataTransport conn = state.connection;
        state.connection = null;
        if (conn != null) {
            conn.released = true;
            coord.dataTransports.remove(conn.connectionId);
            coord.dataByConnection.remove(conn.connectionId);
            if (!conn.transportGone) {
                try (IdsServiceConnectorCoordinator.PacketBatch teardown = abort
                        ? coord.transport.abortConnection(conn.connectionId)
                        : coord.transport.closeConnection(conn.connectionId)) {
                    IdsModernSessionCoordinator.addPackets(output, teardown.packets());
                } catch (RuntimeException ignored) {
                }
            }
        }
        if ((conn == null || abort) && route != null && route.dedicatedService) {
            try (IdsServiceConnectorCoordinator.PacketBatch aborted =
                         coord.transport.abortDedicatedService(route)) {
                IdsModernSessionCoordinator.addPackets(output, aborted.packets());
            } catch (RuntimeException ignored) {
            }
        }
        state.close();
        output.events.add(
                IdsModernSessionCoordinator.SessionEvent.rawStream(
                        IdsModernSessionCoordinator.EventType.RAW_STREAM_CLOSED,
                        connId,
                        connectorService,
                        parsed.service,
                        null));
        return true;
    }

    IdsModernSessionCoordinator.Output sendControlMessage(
            IdsControlChannelCodec.Message message) {
        coord.requireUsable();
        coord.requireControlReady();
        if (message == null) {
            throw new IllegalArgumentException(
                    "IDS control message is absent");
        }
        IdsModernSessionCoordinator.OutputBuilder output =
                new IdsModernSessionCoordinator.OutputBuilder();
        byte[] frame =
                IdsControlChannelCodec.encodeFramed(
                        message);
        try {
            coord.sendApplication(
                    activeControlConnection(),
                    frame,
                    output);
            return output.build();
        } catch (RuntimeException failure) {
            output.close();
            throw coord.fail(
                    failure);
        } finally {
            IdsModernSessionCoordinator.wipe(
                    frame);
        }
    }

    IdsModernSessionCoordinator.Output startOutgoingService(
            IdsServiceConnectorName name) {
        coord.requireUsable();
        coord.requireControlReady();
        if (name == null) {
            throw new IllegalArgumentException(
                    "IDS service-connector name is absent");
        }
        String service =
                name.encode();
        IdsModernSessionCoordinator.DataState state =
                coord.dataByService.get(
                        service);
        IdsModernSessionCoordinator.OutputBuilder output =
                new IdsModernSessionCoordinator.OutputBuilder();
        try {
            if (state == null) {
                state =
                        new IdsModernSessionCoordinator.DataState(coord, 
                                service,
                                IdsIpsecServiceRoute.localDelivery(
                                        name),
                                IdsEncryptedDataChannelSession.openOutgoing(
                                        coord.setupPorts,
                                        coord.ssrcs,
                                        coord.random,
                                        name));
                coord.dataByService.put(
                        service,
                        state);
            }
            coord.dataChannelEngine.startDataConnector(
                    state,
                    output);
            coord.drainDeferredPackets(
                    output);
            return output.build();
        } catch (RuntimeException failure) {
            output.close();
            throw coord.fail(
                    failure);
        }
    }

    void ensureControlHello(IdsModernSessionCoordinator.OutputBuilder output) {
        long active = activeControlConnection();
        if (active != 0 && coord.transport.isServiceActive(active)) {
            if (coord.control == null || !coord.control.localHelloSent()) {
                if (coord.control == null) {
                    coord.control = coord.newControlSession();
                    coord.controlConnectionId = active;
                }
                if (!coord.control.localHelloSent()) {
                    byte[] hello =
                            coord.control.startHello();
                    try {
                        coord.observeOutgoingFrame("hello", IdsIpsecServiceRoute.CONTROL_SERVICE, 1, false, hello);
                        coord.sendApplication(
                                active,
                                hello,
                                output);
                        output.events.add(
                                IdsModernSessionCoordinator.SessionEvent.simple(
                                        IdsModernSessionCoordinator.EventType.CONTROL_HELLO_SENT,
                                        active,
                                        IdsIpsecServiceRoute.CONTROL_SERVICE,
                                        null));
                    } finally {
                        IdsModernSessionCoordinator.wipe(
                                hello);
                    }
                }
            }
        }
    }

    void acceptControlService(
            IdsServiceConnectorCoordinator.ConnectionEvent event,
            IdsModernSessionCoordinator.OutputBuilder output) {
        if (event.route == null
                || !IdsIpsecServiceRoute.isControlRoute(event.route)) {
            throw new IllegalArgumentException(
                    "IDS control service arrived on the wrong route");
        }
        if (coord.isLegacyS3ControlOnClassC()
                && event.route.networkRelayDataClass == IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_D
                && (coord.control == null || !coord.control.remoteHelloReceived())) {
            if (coord.controlConnectionId != 0 && coord.controlConnectionId != event.connectionId) {
                try (IdsServiceConnectorCoordinator.PacketBatch aborted =
                             coord.transport.abortConnection(coord.controlConnectionId)) {
                    IdsModernSessionCoordinator.addPackets(output, aborted.packets());
                }
                coord.controlConnectionId = 0;
                coord.controlOpenRequested = false;
            }
            coord.clearLegacyS3ClassCControlOverride();
            if (IdsModernSessionCoordinator.diagnosticLogger != null) {
                IdsModernSessionCoordinator.diagnosticLogger.accept(
                        "IDS: Watch opened Class-D control despite stored watchOS 6-8 build "
                                + "(likely post-OTA upgrade); switching to Class-D control.");
            }
        }
        if (coord.control != null) {
            if (coord.controlConnectionId
                    == event.connectionId) {
                // 21S71: an early data Setup may create the peer session
                // before our outgoing control connector is accepted. That
                // reserved id does not mean Hello was sent; the peer still
                // needs our instance and service map.
                coord.controlOpenRequested = false;
                ensureControlHello(output);
                return;
            }
            if (coord.controlConnectionId != 0
                    && coord.transport.isServiceActive(coord.controlConnectionId)) {
                return;
            }
            coord.resetControlState();
        }

        if (coord.control == null) {
            coord.control = coord.newControlSession();
        }
        coord.controlConnectionId =
                event.connectionId;
        coord.controlOpenRequested = false;
        output.events.add(
                IdsModernSessionCoordinator.SessionEvent.simple(
                        IdsModernSessionCoordinator.EventType.CONTROL_SERVICE_ACCEPTED,
                        coord.controlConnectionId,
                        IdsIpsecServiceRoute.CONTROL_SERVICE,
                        null));

        byte[] hello =
                coord.control.startHello();
        try {
            coord.observeOutgoingFrame("hello", IdsIpsecServiceRoute.CONTROL_SERVICE, 1, false, hello);
            coord.sendApplication(
                    activeControlConnection(),
                    hello,
                    output);
            output.events.add(
                    IdsModernSessionCoordinator.SessionEvent.simple(
                            IdsModernSessionCoordinator.EventType.CONTROL_HELLO_SENT,
                            coord.controlConnectionId,
                            IdsIpsecServiceRoute.CONTROL_SERVICE,
                            null));
        } finally {
            IdsModernSessionCoordinator.wipe(
                    hello);
        }
    }

    long activeControlConnection() {
        if (coord.controlConnectionId != 0 && coord.transport.isServiceActive(coord.controlConnectionId)) {
            return coord.controlConnectionId;
        }
        long active = coord.transport.findActiveControlConnectionId();
        if (active != 0) {
            coord.controlConnectionId = active;
            return active;
        }
        return coord.controlConnectionId;
    }

    void acceptControlBytes(
            byte[] bytes,
            IdsModernSessionCoordinator.OutputBuilder output) {
        if (coord.control == null
                || coord.controlConnectionId == 0) {
            throw new IllegalStateException(
                    "IDS control bytes arrived before service acceptance");
        }
        List<IdsControlChannelCodec.Message> messages =
                coord.control.acceptTcpBytes(
                        bytes);
        try {
            for (IdsControlChannelCodec.Message message :
                    messages) {
                output.events.add(
                        IdsModernSessionCoordinator.SessionEvent.controlMessage(
                                coord.controlConnectionId,
                                message.type,
                                IdsModernSessionCoordinator.controlMessageLength(
                                        message),
                                IdsModernSessionCoordinator.controlMessageDetail(
                                        message)));
                if (message
                        instanceof IdsControlChannelCodec.HelloMessage) {
                    IdsControlChannelSession.Compatibility compatibility =
                            coord.control.compatibility();
                    if (compatibility
                            == IdsControlChannelSession
                            .Compatibility.NO_OVERLAP) {
                        IdsControlChannelSession.RemoteHello peer = coord.control.remoteHello();
                        CompanionProtocolProfile adapted = CompanionProtocolProfile.forPeerRangeOrNull(
                                peer.minCompatibilityVersion, peer.maxCompatibilityVersion);
                        if (adapted != null && adapted != coord.profile && !coord.profileAdaptationAttempted) {
                            coord.profileAdaptationAttempted = true;
                            long staleId = coord.controlConnectionId;
                            CompanionProtocolProfile previous = coord.profile;
                            output.events.add(
                                    IdsModernSessionCoordinator.SessionEvent.controlProfileMismatch(
                                            staleId,
                                            previous,
                                            adapted,
                                            peer.maxCompatibilityVersion,
                                            peer.productBuildVersion,
                                            peer.productVersion,
                                            peer.deviceUniqueId));
                            try (IdsServiceConnectorCoordinator.PacketBatch aborted =
                                         coord.transport.abortConnection(staleId)) {
                                IdsModernSessionCoordinator.addPackets(output, aborted.packets());
                            }
                            coord.resetControlState();
                            coord.adoptProfileAfterControlReset(adapted);
                            coord.controlExchange.reopenControlService(output);
                            break;
                        }
                        throw new IllegalArgumentException(
                                "Peer IDS Hello has no compatible version");
                    }
                    coord.controlTransientRetries = 0;
                    if (coord.directMessagingSupported && coord.profile.supportsDirectMsgInfo()) {
                        IdsControlChannelCodec.DirectMsgInfoMessage info =
                                IdsControlChannelCodec.DirectMsgInfoMessage.basicVersionOne();
                        byte[] frame = null;
                        try {
                            frame = IdsControlChannelCodec.encodeFramed(info);
                            coord.sendApplication(activeControlConnection(), frame, output);
                            output.events.add(IdsModernSessionCoordinator.SessionEvent.simple(IdsModernSessionCoordinator.EventType.DIRECT_MESSAGING_INFO_SENT,
                                    coord.controlConnectionId, IdsIpsecServiceRoute.CONTROL_SERVICE,
                                    info.capabilitySummary()));
                        } finally { IdsModernSessionCoordinator.wipe(frame); info.destroy(); }
                    }
                    output.events.add(
                            IdsModernSessionCoordinator.SessionEvent.simple(
                                    IdsModernSessionCoordinator.EventType.CONTROL_HELLO_RECEIVED,
                                    coord.controlConnectionId,
                                    IdsIpsecServiceRoute.CONTROL_SERVICE,
                                    null));
                    output.events.add(
                            IdsModernSessionCoordinator.SessionEvent.controlReady(
                                    coord.controlConnectionId,
                                    compatibility));
                } else if (message
                        instanceof IdsControlChannelCodec
                        .SetupEncryptedChannelMessage setup) {
                    acceptEncryptedSetup(
                            setup,
                            output);
                } else if (message
                        instanceof IdsControlChannelCodec
                        .SetupChannelMessage setup) {
                    acceptDirectSetup(
                            setup,
                            output);
                } else if (message
                        instanceof IdsControlChannelCodec
                        .DirectMsgInfoMessage) {
                    // Each side sends its own announcement after Hello; this
                    // is not a request/reply exchange and must not be echoed.
                } else if (message instanceof IdsControlChannelCodec.CloseChannelMessage close) {
                    acceptCloseChannel(close, output);
                } else if (message
                        instanceof IdsControlChannelCodec
                        .GenericControlMessage) {
                    // Compression/Fairplay/OTR: log via CONTROL_MESSAGE.
                } else {
                    throw new IllegalArgumentException(
                            "Unsupported production IDS control message");
                }
            }
        } finally {
            IdsModernSessionCoordinator.destroyControlMessages(
                    messages);
        }
    }

    /**
     * 21S71 IDSUTunController closes a data channel with CloseChannel.
     * Only a Close that names the current Setup's GUID pair retires that lane;
     * a late Close for a superseded attempt must not tear down its successor.
     */
    void acceptCloseChannel(
            IdsControlChannelCodec.CloseChannelMessage message,
            IdsModernSessionCoordinator.OutputBuilder output) {
        coord.callMedia.end(message);
        IdsServiceConnectorName key;
        try {
            key = IdsServiceConnectorName.of(message.account, message.service, message.name);
        } catch (IllegalArgumentException unknownService) {
            return;
        }
        IdsModernSessionCoordinator.DataState state = coord.dataByService.get(key.encode());
        boolean matched = state != null && !state.stateClosed && state.setup.matchesClose(message);
        if (IdsModernSessionCoordinator.diagnosticLogger != null) IdsModernSessionCoordinator.diagnosticLogger.accept(
                "IDS DATA CLOSE: matchedCurrentSetup=" + matched + "; identifiers logged=false.");
        if (!matched) return;
        boolean raw = state.isRawStream();
        long connId = state.connection != null ? state.connection.connectionId : 0L;
        IdsIpsecServiceRoute route = state.route;
        String service = state.service;
        coord.dataByService.remove(key.encode());
        coord.dataJoins.forgetSetup(key);
        state.close();
        if (raw) {
            if (connId == 0L && route != null && route.dedicatedService) {
                try (IdsServiceConnectorCoordinator.PacketBatch aborted =
                             coord.transport.abortDedicatedService(route)) {
                    IdsModernSessionCoordinator.addPackets(output, aborted.packets());
                } catch (RuntimeException ignored) {
                }
            }
            output.events.add(
                    IdsModernSessionCoordinator.SessionEvent.rawStream(
                            IdsModernSessionCoordinator.EventType.RAW_STREAM_CLOSED,
                            connId,
                            service,
                            key.service,
                            null));
        }
    }

    void acceptDirectSetup(
            IdsControlChannelCodec.SetupChannelMessage incoming,
            IdsModernSessionCoordinator.OutputBuilder output) {
        if (replyToCallMediaSetup(incoming, output)) return;
        boolean isReply = incoming.forLocalGuid != null;
        IdsModernSessionCoordinator.DataState state = findDataState(
                incoming.account,
                incoming.service,
                incoming.name,
                isReply);

        IdsServiceConnectorName parsedConnector = null;
        IdsEncryptedChannelPolicy.ChannelSpec optedInSpec = null;
        if (incoming.account != null && incoming.service != null && incoming.name != null) {
            try {
                parsedConnector = IdsServiceConnectorName.of(
                        incoming.account,
                        incoming.service,
                        incoming.name);
                optedInSpec = coord.encryptedChannelPolicy.match(parsedConnector);
            } catch (IllegalArgumentException ignored) {
                parsedConnector = null;
                optedInSpec = null;
            }
        }

        if (state != null
                && !isReply
                && optedInSpec != null
                && optedInSpec.allowSupersedeOnReSetup()
                && state.isRawStream()) {
            long supersededConnId = state.connection != null ? state.connection.connectionId : 0L;
            String supersededService = state.service;
            IdsIpsecServiceRoute supersededRoute = state.route;
            coord.dataByService.remove(supersededService);
            state.close();
            if (supersededConnId == 0L && supersededRoute != null && supersededRoute.dedicatedService) {
                try (IdsServiceConnectorCoordinator.PacketBatch aborted =
                             coord.transport.abortDedicatedService(supersededRoute)) {
                    IdsModernSessionCoordinator.addPackets(output, aborted.packets());
                } catch (RuntimeException ignored) {
                }
            }
            coord.dataJoins.clearPendingSetup(parsedConnector);
            output.events.add(
                    IdsModernSessionCoordinator.SessionEvent.rawStream(
                            IdsModernSessionCoordinator.EventType.RAW_STREAM_SUPERSEDED,
                            supersededConnId,
                            supersededService,
                            parsedConnector.service,
                            null));
            state = null;
        }

        if (state == null) {
            if (isReply) {
                return;
            }
            replyToIncomingPlainSetup(
                    incoming,
                    output);
            return;
        }
        if (isReply) {
            if (!incoming.forLocalGuid.equalsIgnoreCase(state.setup.localGuid())
                    || state.setup.established()) {
                return;
            }
            state.setup.markPlaintextEstablished(incoming.remoteConnectionGuid);
            completeSetupEstablishment(
                    state,
                    output);
            return;
        }
        if (!state.setup.established()) {
            state.setup.markPlaintextEstablished(incoming.remoteConnectionGuid);
            state.awaitIncomingConnector =
                    true;
            sendPlainSetupReply(
                    incoming,
                    state.setup.localGuid(),
                    output);
            output.events.add(
                    IdsModernSessionCoordinator.SessionEvent.simple(
                            IdsModernSessionCoordinator.EventType.DATA_SETUP_REPLIED,
                            coord.controlConnectionId,
                            state.service,
                            null));
            completeSetupEstablishment(
                    state,
                    output);
            return;
        }
        completeSetupEstablishment(
                state,
                output);
    }

    private boolean replyToCallMediaSetup(IdsControlChannelCodec.Message message,
            IdsModernSessionCoordinator.OutputBuilder output) {
        byte[] reply = coord.callMedia.setup(message);
        if (reply == null) return false;
        try {
            coord.sendApplication(activeControlConnection(), reply, output);
            var logger = IdsModernSessionCoordinator.diagnosticLogger;
            if (logger != null) logger.accept("CALL MEDIA: native UDP Setup replied; currentSession=true.");
            return true;
        } finally { IdsModernSessionCoordinator.wipe(reply); }
    }

    void replyToIncomingPlainSetup(
            IdsControlChannelCodec.SetupChannelMessage incoming,
            IdsModernSessionCoordinator.OutputBuilder output) {
        IdsServiceConnectorName connectorName;
        try {
            connectorName =
                    IdsServiceConnectorName.of(
                            incoming.account,
                            incoming.service,
                            incoming.name);
        } catch (IllegalArgumentException unknownLane) {
            return;
        }
        IdsEncryptedChannelPolicy.ChannelSpec optedInSpec =
                coord.encryptedChannelPolicy.match(connectorName);
        IdsIpsecServiceRoute route;
        IdsIpsecServiceRoute dedicatedRoute = null;
        IdsEncryptedChannelPolicy.FramingMode framingMode =
                IdsEncryptedChannelPolicy.FramingMode.SOCKET_PAIR;
        boolean passiveAwaitPeer = true;
        if (optedInSpec != null) {
            if (optedInSpec.requireControlReady()
                    && (coord.control == null || !coord.control.remoteHelloReceived())) {
                return;
            }
            route = optedInSpec.route();
            dedicatedRoute = route;
            framingMode = optedInSpec.framingMode();
            passiveAwaitPeer =
                    optedInSpec.direction() == IdsEncryptedChannelPolicy.ConnectorDirection.PASSIVE_AWAIT_PEER;
        } else {
            try {
                route = IdsIpsecServiceRoute.localDelivery(connectorName);
            } catch (IllegalArgumentException unknownLane) {
                return;
            }
        }
        String service =
                connectorName.encode();
        IdsModernSessionCoordinator.DataState existing =
                coord.dataByService.get(
                        service);
        if (existing != null) {
            if (!existing.setup.established()) {
                existing.setup.markPlaintextEstablished(incoming.remoteConnectionGuid);
                existing.awaitIncomingConnector = passiveAwaitPeer;
                sendPlainSetupReply(
                        incoming,
                        existing.setup.localGuid(),
                        output);
                output.events.add(
                        IdsModernSessionCoordinator.SessionEvent.simple(
                                IdsModernSessionCoordinator.EventType.DATA_SETUP_REPLIED,
                                coord.controlConnectionId,
                                existing.service,
                                null));
            }
            completeSetupEstablishment(
                    existing,
                    output);
            return;
        }
        IdsEncryptedDataChannelSession session =
                IdsEncryptedDataChannelSession.openPlainEstablished(
                        coord.random,
                        incoming,
                        dedicatedRoute);
        IdsModernSessionCoordinator.DataState state =
                new IdsModernSessionCoordinator.DataState(coord,
                        service,
                        route,
                        session,
                        framingMode);
        coord.dataByService.put(
                service,
                state);
        state.awaitIncomingConnector = passiveAwaitPeer;
        sendPlainSetupReply(
                incoming,
                session.localGuid(),
                output);
        output.events.add(
                IdsModernSessionCoordinator.SessionEvent.simple(
                        IdsModernSessionCoordinator.EventType.DATA_SETUP_REPLIED,
                        coord.controlConnectionId,
                        service,
                        null));
        completeSetupEstablishment(
                state,
                output);
    }

    void sendPlainSetupReply(
            IdsControlChannelCodec.SetupChannelMessage incoming,
            String localGuid,
            IdsModernSessionCoordinator.OutputBuilder output) {
        IdsControlChannelCodec.SetupChannelMessage reply =
                new IdsControlChannelCodec.SetupChannelMessage(
                        incoming.type,
                        incoming.protocol,
                        incoming.localPort,
                        incoming.remotePort,
                        localGuid,
                        incoming.remoteConnectionGuid,
                        incoming.account,
                        incoming.service,
                        incoming.name,
                        incoming.directFlags);
        byte[] frame = null;
        try {
            frame =
                    IdsControlChannelCodec.encodeFramed(
                            reply);
            coord.sendApplication(
                    activeControlConnection(),
                    frame,
                    output);
        } finally {
            reply.destroy();
            IdsModernSessionCoordinator.wipe(
                    frame);
        }
    }

    void acceptEncryptedSetup(
            IdsControlChannelCodec.SetupEncryptedChannelMessage incoming,
            IdsModernSessionCoordinator.OutputBuilder output) {
        if (replyToCallMediaSetup(incoming, output)) return;
        boolean isReply = incoming.forLocalGuid != null;
        IdsModernSessionCoordinator.DataState state = findDataState(
                incoming.account,
                incoming.service,
                incoming.name,
                isReply);

        IdsServiceConnectorName parsedConnector = null;
        IdsEncryptedChannelPolicy.ChannelSpec optedInSpec = null;
        if (incoming.account != null && incoming.service != null && incoming.name != null) {
            try {
                parsedConnector = IdsServiceConnectorName.of(
                        incoming.account,
                        incoming.service,
                        incoming.name);
                optedInSpec = coord.encryptedChannelPolicy.match(parsedConnector);
            } catch (IllegalArgumentException ignored) {
                parsedConnector = null;
                optedInSpec = null;
            }
        }

        if (state != null
                && !isReply
                && optedInSpec != null
                && optedInSpec.allowSupersedeOnReSetup()
                && state.isRawStream()) {
            if (state.setup.established()) {
                IdsSetupGuidReconciler.Decision decision = IdsSetupGuidReconciler.reconcile(
                        state.setup.localGuid(),
                        true,
                        incoming);
                if (decision.action != IdsSetupGuidReconciler.Action.REPLACE_STALE_CONNECTION_AND_REPLY) {
                    return;
                }
            }
            long supersededConnId = state.connection != null ? state.connection.connectionId : 0;
            String supersededService = state.service;
            coord.dataByService.remove(supersededService);
            state.close();
            coord.dataJoins.clearPendingSetup(parsedConnector);
            output.events.add(
                    IdsModernSessionCoordinator.SessionEvent.rawStream(
                            IdsModernSessionCoordinator.EventType.RAW_STREAM_SUPERSEDED,
                            supersededConnId,
                            supersededService,
                            parsedConnector.service,
                            null));
            state = null;
        }

        if (state == null) {
            if (incoming.forLocalGuid != null) {
                // A stale or retransmitted reply must not tear down the
                // session; the lane it belonged to is simply gone.
                java.util.function.Consumer<String> logger =
                        IdsModernSessionCoordinator.diagnosticLogger;
                if (logger != null) {
                    logger.accept(
                            "IDS SETUP REPLY IGNORED: no local connection for guid; name="
                                    + incoming.name);
                }
                return;
            }
            IdsServiceConnectorName connectorName =
                    parsedConnector != null
                            ? parsedConnector
                            : IdsServiceConnectorName.of(
                                    incoming.account,
                                    incoming.service,
                                    incoming.name);
            IdsIpsecServiceRoute route = null;
            IdsIpsecServiceRoute dedicatedRoute = null;
            IdsEncryptedChannelPolicy.FramingMode framingMode =
                    IdsEncryptedChannelPolicy.FramingMode.SOCKET_PAIR;
            boolean passiveAwaitPeer = false;

            if (optedInSpec != null) {
                if (optedInSpec.requireControlReady()
                        && (coord.control == null || !coord.control.remoteHelloReceived())) {
                    java.util.function.Consumer<String> logger =
                            IdsModernSessionCoordinator.diagnosticLogger;
                    if (logger != null) {
                        logger.accept(
                                "IDS ENCRYPTED SETUP DEFERRED: control Hello incomplete for opted-in service="
                                        + connectorName.service);
                    }
                    return;
                }
                route = optedInSpec.route();
                dedicatedRoute = route;
                framingMode = optedInSpec.framingMode();
                passiveAwaitPeer =
                        optedInSpec.direction() == IdsEncryptedChannelPolicy.ConnectorDirection.PASSIVE_AWAIT_PEER;
            } else {
                try {
                    route =
                            IdsIpsecServiceRoute.localDelivery(
                                    connectorName);
                } catch (IllegalArgumentException notLocalDelivery) {
                    // watchOS 26.6 buddy can open a new encrypted data channel
                    // under a non-localdelivery account/service late in setup
                    // (live 0.2.190 16:44: the Watch's new channel killed the
                    // whole session with "IDS IPsec data route requires
                    // localdelivery" and pairing stalled). Route by the UTun
                    // runtime identifier instead of dying.
                    try {
                        route =
                                IdsIpsecServiceRoute.localDelivery(
                                        IdsServiceConnectorName.localDelivery(
                                                connectorName.name));
                    } catch (IllegalArgumentException unknownIdentifier) {
                        java.util.function.Consumer<String> logger =
                                IdsModernSessionCoordinator.diagnosticLogger;
                        if (logger != null) {
                            logger.accept(
                                    "IDS ENCRYPTED SETUP IGNORED: unroutable connector="
                                            + connectorName.encode());
                        }
                        return;
                    }
                    java.util.function.Consumer<String> logger =
                            IdsModernSessionCoordinator.diagnosticLogger;
                    if (logger != null) {
                        logger.accept(
                                "IDS ENCRYPTED SETUP: non-localdelivery connector="
                                        + connectorName.encode()
                                        + " routed by UTun identifier");
                    }
                }
            }
            String service =
                    connectorName.encode();
            IdsEncryptedDataChannelSession.ResponderStart responder =
                    IdsEncryptedDataChannelSession
                            .respondToInitialRequest(
                                    coord.ssrcs,
                                    coord.random,
                                    incoming,
                                    dedicatedRoute);
            byte[] replyFrame = null;
            IdsEncryptedDataChannelSession session = null;
            try {
                replyFrame =
                        IdsControlChannelCodec.encodeFramed(
                                responder.reply);
                OrdinaryIkeAuth.DataClass dc =
                        route.networkRelayDataClass == IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_D
                                ? OrdinaryIkeAuth.DataClass.CLASS_D
                                : OrdinaryIkeAuth.DataClass.CLASS_C;
                if (responder.reply.localPort != 0) {
                    coord.transport.listenDataPort(
                            dc,
                            responder.reply.localPort);
                }
                coord.sendApplication(
                        activeControlConnection(),
                        replyFrame,
                        output);
                session =
                        responder.takeSession();
                state =
                        new IdsModernSessionCoordinator.DataState(coord,
                                service,
                                route,
                                session,
                                framingMode);
                state.awaitIncomingConnector = passiveAwaitPeer;
                session = null;
                coord.dataByService.put(
                        service,
                        state);
                output.events.add(
                        IdsModernSessionCoordinator.SessionEvent.simple(
                                IdsModernSessionCoordinator.EventType.DATA_SETUP_REPLIED,
                                coord.controlConnectionId,
                                service,
                                null));
            } finally {
                responder.close();
                if (session != null) {
                    session.close();
                }
                IdsModernSessionCoordinator.wipe(
                        replyFrame);
            }
        } else {
            state.setup.acceptPeerSetup(
                    incoming);
        }

        completeSetupEstablishment(
                state,
                output);
    }

    IdsModernSessionCoordinator.DataState findDataState(
            String account,
            String service,
            String name,
            boolean isReply) {
        IdsModernSessionCoordinator.DataState state = null;
        if (account != null && service != null && name != null) {
            try {
                IdsServiceConnectorName connectorName =
                        IdsServiceConnectorName.of(
                                account,
                                service,
                                name);
                state = coord.dataByService.get(connectorName.encode());
            } catch (Exception ignored) {
            }
        }
        if (state == null && isReply) {
            if (name != null) {
                for (IdsModernSessionCoordinator.DataState candidate : coord.dataByService.values()) {
                    if (candidate.isRawStream()) continue;
                    if (IdsModernSessionCoordinator.serviceMatches(name, candidate.service)
                            || IdsModernSessionCoordinator.serviceMatches(candidate.service, name)) {
                        state = candidate;
                        break;
                    }
                }
            }
            if (state == null && service != null) {
                for (IdsModernSessionCoordinator.DataState candidate : coord.dataByService.values()) {
                    if (candidate.isRawStream()) continue;
                    if (IdsModernSessionCoordinator.serviceMatches(service, candidate.service)
                            || IdsModernSessionCoordinator.serviceMatches(candidate.service, service)) {
                        state = candidate;
                        break;
                    }
                }
            }
            if (state == null) {
                for (IdsModernSessionCoordinator.DataState candidate : coord.dataByService.values()) {
                    if (candidate.isRawStream()) continue;
                    if (!candidate.setup.established() || candidate.connection == null) {
                        state = candidate;
                        break;
                    }
                }
                if (state == null) {
                    for (IdsModernSessionCoordinator.DataState candidate : coord.dataByService.values()) {
                        if (!candidate.isRawStream()) {
                            state = candidate;
                            break;
                        }
                    }
                }
            }
        }
        return state;
    }

    void completeSetupEstablishment(
            IdsModernSessionCoordinator.DataState state,
            IdsModernSessionCoordinator.OutputBuilder output) {
        if (state == null
                || !state.setup.established()) {
            return;
        }
        output.events.add(
                IdsModernSessionCoordinator.SessionEvent.simple(
                        IdsModernSessionCoordinator.EventType.DATA_SETUP_ESTABLISHED,
                        coord.controlConnectionId,
                        state.service,
                        null));
        if (state.isRawStream() && state.connection != null) {
            return;
        }
        IdsDataChannelJoinState.Result<IdsModernSessionCoordinator.DataTransport> joined =
                coord.dataJoins.receiveSetup(
                        IdsServiceConnectorName.parseLenient(state.service));
        switch (joined.action) {
            case START_OUTGOING_CONNECTOR -> {
                if (state.connection == null
                        && !state.awaitIncomingConnector) {
                    coord.dataChannelEngine.startDataConnector(
                            state,
                            output);
                }
            }
            case WAITING_FOR_SERVICE_CONNECTION -> {
            }
            case JOINED ->
                    coord.dataChannelEngine.attachDataTransport(
                            state,
                            joined.connection,
                            output);
            case CACHED_FOR_LATER_SETUP -> {
            }
        }
    }

    void reopenControlService(
            IdsModernSessionCoordinator.OutputBuilder output) {
        try (IdsServiceConnectorCoordinator.OpenResult opened =
                     coord.transport.openService(
                             coord.controlRoute())) {
            coord.controlConnectionId = opened.connectionId;
            coord.controlOpenRequested = true;
            IdsModernSessionCoordinator.addPacket(
                    output,
                    opened.packet());
            output.events.add(
                    IdsModernSessionCoordinator.SessionEvent.simple(
                            IdsModernSessionCoordinator.EventType.CONTROL_CONNECT_STARTED,
                            opened.connectionId,
                            IdsIpsecServiceRoute.CONTROL_SERVICE,
                            null));
        } catch (IllegalStateException alreadyStarted) {
            // An outgoing control attempt is already pending.
        }
    }
}
