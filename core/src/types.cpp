#include "firefly/types.hpp"

namespace firefly {

std::string_view ToString(MessageState state) {
  switch (state) {
    case MessageState::Queued:
      return "Queued";
    case MessageState::Sending:
      return "Sending";
    case MessageState::Relayed:
      return "Relayed";
    case MessageState::Delivered:
      return "Delivered";
    case MessageState::Read:
      return "Read";
    case MessageState::Expired:
      return "Expired";
    case MessageState::Failed:
      return "Failed";
  }
  return "Unknown";
}

std::string_view ToString(RoutingAlgorithm algorithm) {
  switch (algorithm) {
    case RoutingAlgorithm::ControlledFlooding:
      return "controlled_flooding";
    case RoutingAlgorithm::Gossip:
      return "gossip";
    case RoutingAlgorithm::ShortestPath:
      return "shortest_path";
    case RoutingAlgorithm::SprayAndWait:
      return "spray_and_wait";
    case RoutingAlgorithm::Adaptive:
      return "adaptive";
  }
  return "controlled_flooding";
}

}  // namespace firefly
