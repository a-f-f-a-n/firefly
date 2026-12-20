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

}  // namespace firefly
