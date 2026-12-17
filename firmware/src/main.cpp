#include <Arduino.h>
#include <HTTPClient.h>
#include <NimBLEDevice.h>
#include <WebServer.h>
#include <WiFi.h>
#include <esp_timer.h>
#include <mqtt_client.h>

#include <algorithm>
#include <atomic>
#include <cassert>
#include <iterator>
#include <optional>
#include <string>
#include <vector>

#include "MiBeacon.h"
#include "Report.h"
#include "SensorConfig.h"
#include "SensorState.h"

#if !__has_include("config.h")
#error "Copy include/config.example.h to include/config.h and fill it in."
#endif
#include "config.h"

namespace {

constexpr unsigned long kSerialBaud = 115200;
constexpr uint16_t kMiBeaconServiceUuid = 0xFE95;
// Scanning half the time leaves the shared radio free for Wi-Fi.
constexpr uint16_t kScanIntervalMs = 100;
constexpr uint16_t kScanWindowMs = 50;
constexpr size_t kAdvertQueueLength = 16;
constexpr size_t kMaxStrangers = 16;
constexpr uint16_t kMetricsPort = 80;
constexpr uint16_t kPostTimeoutMs = 3000;
constexpr uint32_t kConfigErrorRepeatMs = 5000;
constexpr uint32_t kWifiRetryMs = 15000;

// One advertisement on its way from the BLE task to loop().
struct Advert {
  uint8_t sensorIndex;
  int8_t rssiDbm;
  uint8_t length;
  uint8_t serviceData[mibeacon::kMaxFrameLength];
};

struct Sensor {
  mibeacon::Device device;
  std::string name;  // sanitized; state.reading.name points into it
  SensorState state;
};

constexpr size_t kSensorCount = std::size(SENSORS);
static_assert(kSensorCount <= UINT8_MAX, "Advert::sensorIndex is one byte");

// loop() owns the sensors. The BLE task only reads `device`, which never
// changes once setup() has started the scan.
Sensor sensors[kSensorCount];
QueueHandle_t adverts;
esp_mqtt_client_handle_t mqtt;           // null while MQTT is off
std::atomic<bool> mqttConnected{false};  // written by the MQTT client task
WebServer metricsServer(kMetricsPort);

uint32_t uptimeSeconds() {
  constexpr int64_t kMicrosPerSecond = 1000000;
  return static_cast<uint32_t>(esp_timer_get_time() / kMicrosPerSecond);
}

[[noreturn]] void haltOnBadConfig(const SensorConfig& config,
                                  ConfigError error) {
  while (true) {
    log_e("config.h, sensor \"%s\": %s", config.name, describe(error));
    delay(kConfigErrorRepeatMs);
  }
}

void loadSensors() {
  for (size_t i = 0; i < kSensorCount; ++i) {
    const ParsedSensor parsed = parseSensor(SENSORS[i]);
    if (parsed.error != ConfigError::None) {
      haltOnBadConfig(SENSORS[i], parsed.error);
    }
    for (size_t earlier = 0; earlier < i; ++earlier) {
      if (sensors[earlier].name == parsed.name) {
        haltOnBadConfig(SENSORS[i], ConfigError::DuplicateName);
      }
    }
    if (parsed.name != SENSORS[i].name) {
      log_w("config.h, sensor \"%s\": published as \"%s\"", SENSORS[i].name,
            parsed.name.c_str());
    }
    sensors[i].device = parsed.device;
    sensors[i].name = parsed.name;
    sensors[i].state.reading.name = sensors[i].name.c_str();
    sensors[i].state.reading.mac = SENSORS[i].mac;
  }
}

void publishToMqtt(const SensorReading& reading, const std::string& json) {
  constexpr int kAtMostOnce = 0;
  constexpr int kRetained = 1;  // a late subscriber still gets the last reading
  if (mqtt == nullptr) return;
  // The client reports a QoS 0 message it drops while offline as sent.
  if (!mqttConnected) {
    log_w("MQTT is not connected, reading not published");
    return;
  }
  const std::string topic = std::string(MQTT_TOPIC_PREFIX) + "/" + reading.name;
  const int messageId = esp_mqtt_client_publish(
      mqtt, topic.c_str(), json.c_str(), static_cast<int>(json.size()),
      kAtMostOnce, kRetained);
  if (messageId < 0) log_w("MQTT publish to %s failed", topic.c_str());
}

// shortcut: blocks loop() for up to the timeout, move the POST to its own
// task if the endpoint is slow enough to fill the advert queue.
void postToHttp(const std::string& json) {
  if (POST_URL[0] == '\0') return;
  HTTPClient http;
  if (!http.begin(POST_URL)) {
    log_w("POST_URL is not an http(s) URL");
    return;
  }
  http.setConnectTimeout(kPostTimeoutMs);
  http.setTimeout(kPostTimeoutMs);
  http.addHeader("Content-Type", "application/json");
  const int status = http.POST(String(json.c_str()));
  http.end();
  // Negative values are HTTPClient transport errors.
  if (status < 200 || status >= 300) log_w("POST failed, status %d", status);
}

void publish(const SensorReading& reading) {
  const std::string json = toJson(reading);
  log_i("%s", json.c_str());
  publishToMqtt(reading, json);
  postToHttp(json);
}

void recordAdvert(const Advert& advert) {
  Sensor& sensor = sensors[advert.sensorIndex];
  const mibeacon::Frame frame =
      mibeacon::decode(advert.serviceData, advert.length, sensor.device);
  // Sensors also advertise frames that carry no reading.
  if (frame.status == mibeacon::Status::NoMeasurement) return;
  if (frame.status != mibeacon::Status::Ok) {
    log_w("%s: %s", sensor.state.reading.name,
          mibeacon::describe(frame.status));
    return;
  }
  if (applyFrame(sensor.state, frame, advert.rssiDbm, uptimeSeconds())) {
    publish(sensor.state.reading);
  }
}

std::optional<uint8_t> findSensor(const uint8_t* macLittleEndian) {
  for (size_t i = 0; i < kSensorCount; ++i) {
    const auto& mac = sensors[i].device.macLittleEndian;
    if (std::equal(mac.begin(), mac.end(), macLittleEndian)) {
      return static_cast<uint8_t>(i);
    }
  }
  return std::nullopt;
}

const char* describeReadings(const mibeacon::Announcement& heard) {
  if (!heard.carriesObjects) return "no readings in its frames so far";
  if (heard.encrypted) return "encrypted readings, needs its bindkey";
  return "unencrypted readings, use bindkey \"\"";
}

// Lists each nearby Xiaomi device that is not in SENSORS once on serial, so its
// MAC can be copied into config.h. Used from the NimBLE host task only.
class StrangerLog {
 public:
  void note(const NimBLEAddress& address, const mibeacon::Announcement& heard) {
    Stranger* stranger = find(address.getNative());
    const bool hasNews = stranger == nullptr ||
                         (heard.carriesObjects && !stranger->carriedObjects);
    if (!hasNews) return;
    if (stranger == nullptr) {
      if (count_ == strangers_.size()) return;  // enough listed, more is noise
      stranger = &strangers_[count_++];
      std::copy_n(address.getNative(), mibeacon::kMacLength,
                  stranger->macLittleEndian.begin());
    }
    stranger->carriedObjects = heard.carriesObjects;
    log_i("not in SENSORS: %s (product 0x%04X) %s, %s",
          mibeacon::modelName(heard.productId), heard.productId,
          address.toString().c_str(), describeReadings(heard));
  }

 private:
  struct Stranger {
    std::array<uint8_t, mibeacon::kMacLength> macLittleEndian;
    bool carriedObjects;
  };

  Stranger* find(const uint8_t* macLittleEndian) {
    const auto end = strangers_.begin() + count_;
    const auto found = std::find_if(
        strangers_.begin(), end, [macLittleEndian](const Stranger& stranger) {
          return std::equal(stranger.macLittleEndian.begin(),
                            stranger.macLittleEndian.end(), macLittleEndian);
        });
    return found == end ? nullptr : &*found;
  }

  std::array<Stranger, kMaxStrangers> strangers_;
  size_t count_ = 0;
};

class MiBeaconListener : public NimBLEAdvertisedDeviceCallbacks {
  // Runs on the NimBLE host task: copy the frame out and return.
  void onResult(NimBLEAdvertisedDevice* advertised) override {
    const std::string frame =
        advertised->getServiceData(NimBLEUUID(kMiBeaconServiceUuid));
    if (frame.empty() || frame.size() > mibeacon::kMaxFrameLength) return;
    const NimBLEAddress address = advertised->getAddress();
    const std::optional<uint8_t> sensorIndex = findSensor(address.getNative());
    if (!sensorIndex) {
      const auto heard = mibeacon::inspect(
          reinterpret_cast<const uint8_t*>(frame.data()), frame.size());
      if (heard) strangers_.note(address, *heard);
      return;
    }

    Advert advert{*sensorIndex,
                  static_cast<int8_t>(advertised->getRSSI()),
                  static_cast<uint8_t>(frame.size()),
                  {}};
    std::copy(frame.begin(), frame.end(), advert.serviceData);
    if (xQueueSend(adverts, &advert, 0) != pdTRUE) {
      log_w("advert queue full, frame dropped");
    }
  }

  StrangerLog strangers_;
};

void startWifi() {
  WiFi.onEvent(
      [](WiFiEvent_t, WiFiEventInfo_t) {
        log_i("Wi-Fi up, metrics at http://%s/metrics",
              WiFi.localIP().toString().c_str());
      },
      ARDUINO_EVENT_WIFI_STA_GOT_IP);
  WiFi.mode(WIFI_STA);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
}

// The core stops retrying after some disconnect reasons. AUTH_FAIL is one, and
// it shows up at boot on the YD-ESP32-S3 with a correct password.
void keepWifiConnected() {
  static uint32_t lastAttemptMs = 0;
  if (WiFi.status() == WL_CONNECTED) return;
  if (millis() - lastAttemptMs < kWifiRetryMs) return;
  lastAttemptMs = millis();
  log_w("Wi-Fi is down, reconnecting");
  WiFi.reconnect();
}

// Runs on the MQTT client task. A failed connection attempt also raises the
// disconnected event, so only a real change of state is logged.
void trackMqttConnection(void*, esp_event_base_t, int32_t eventId, void*) {
  if (eventId == MQTT_EVENT_CONNECTED) {
    mqttConnected = true;
    log_i("MQTT connected");
  } else if (eventId == MQTT_EVENT_DISCONNECTED) {
    if (mqttConnected.exchange(false)) log_w("MQTT disconnected");
  }
}

void startMqtt() {
  if (MQTT_URI[0] == '\0') return;
  esp_mqtt_client_config_t config = {};
  config.uri = MQTT_URI;
  mqtt = esp_mqtt_client_init(&config);
  if (mqtt == nullptr) {
    log_e("MQTT_URI was rejected, MQTT is off");
    return;
  }
  esp_mqtt_client_register_event(mqtt, MQTT_EVENT_ANY, trackMqttConnection,
                                 nullptr);
  if (esp_mqtt_client_start(mqtt) != ESP_OK) log_e("MQTT client did not start");
}

std::vector<SensorReading> snapshotReadings() {
  const uint32_t now = uptimeSeconds();
  std::vector<SensorReading> readings;
  readings.reserve(kSensorCount);
  for (const Sensor& sensor : sensors) {
    readings.push_back(readingAt(sensor.state, now));
  }
  return readings;
}

void serveMetrics() {
  metricsServer.send(200, "text/plain; version=0.0.4",
                     toPrometheus(snapshotReadings()).c_str());
}

void startMetricsServer() {
  metricsServer.on("/metrics", HTTP_GET, serveMetrics);
  metricsServer.begin();
}

void startScan() {
  static MiBeaconListener listener;
  constexpr bool kReportRepeats = true;  // each new reading reuses the address
  constexpr uint8_t kKeepNoResults = 0;  // deliver to the listener only
  constexpr uint32_t kScanForever = 0;

  NimBLEDevice::init("");
  NimBLEScan* scan = NimBLEDevice::getScan();
  scan->setAdvertisedDeviceCallbacks(&listener, kReportRepeats);
  scan->setActiveScan(false);
  scan->setInterval(kScanIntervalMs);
  scan->setWindow(kScanWindowMs);
  scan->setMaxResults(kKeepNoResults);
  if (!scan->start(kScanForever, nullptr)) log_e("BLE scan did not start");
}

}  // namespace

void setup() {
  Serial.begin(kSerialBaud);
  loadSensors();
  adverts = xQueueCreate(kAdvertQueueLength, sizeof(Advert));
  assert(adverts != nullptr);
  startWifi();
  startMqtt();
  startMetricsServer();
  startScan();
}

void loop() {
  keepWifiConnected();
  metricsServer.handleClient();  // sleeps 1 ms when no client is waiting
  Advert advert;
  while (xQueueReceive(adverts, &advert, 0) == pdTRUE) recordAdvert(advert);
}
