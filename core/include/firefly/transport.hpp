#pragma once

#include <cstdint>
#include <vector>

#include "firefly/types.hpp"

namespace firefly {

class ITransport {
 public:
  virtual ~ITransport() = default;

  virtual bool SendPacket(const DeviceId& peer_id, const std::vector<uint8_t>& packet) = 0;
  virtual std::vector<PeerInfo> ConnectedPeers() const = 0;
};

class IEventSink {
 public:
  virtual ~IEventSink() = default;

  virtual void OnMessageReceived(const DeliveredMessage&) {}
  virtual void OnMessageStateChanged(const MessageId&, MessageState) {}
  virtual void OnPeerUpdated(const PeerInfo&) {}
  virtual void OnNetworkEvent(const NetworkEvent&) {}
};

}  // namespace firefly
