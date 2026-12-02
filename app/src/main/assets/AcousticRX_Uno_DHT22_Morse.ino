#include <DHT.h>

// AcousticRX Morse / OOK receiver transmitter
// Tonal mode remains on D4 (3 kHz calibration) and D5 (FSK read once).
// Morse mode uses D6 (2 kHz envelope calibration) and D7 (Morse read once).
// Morse framing: 800 ms start pulse, 100 ms gap, then
// length byte + payload bytes + CRC-8 (poly 0x07, init 0).
// Each bit is a 2 kHz carrier pulse followed by 50 ms silence:
// 0 = 50 ms ON; 1 = 150 ms ON.

#define DHTPIN 2
#define DHTTYPE DHT22
#define ACOUSTIC_OUT 9
#define TONAL_CALIBRATE_BUTTON 4
#define TONAL_READ_BUTTON 5
#define MORSE_CALIBRATE_BUTTON 6
#define MORSE_READ_BUTTON 7

#define MORSE_CARRIER_HZ 2000
#define MORSE_ZERO_MS 50
#define MORSE_ONE_MS 150
#define MORSE_GAP_MS 50

DHT dht(DHTPIN, DHTTYPE);

bool buttonPressed(uint8_t pin) {
  if (digitalRead(pin) != LOW) return false;
  delay(25);
  if (digitalRead(pin) != LOW) return false;
  while (digitalRead(pin) == LOW) delay(1);
  delay(25);
  return true;
}

void sendMorseBit(bool bitValue) {
  tone(ACOUSTIC_OUT, MORSE_CARRIER_HZ);
  delay(bitValue ? MORSE_ONE_MS : MORSE_ZERO_MS);
  noTone(ACOUSTIC_OUT);
  delay(MORSE_GAP_MS);
}

void sendMorseByte(uint8_t value) {
  for (int8_t bit = 7; bit >= 0; --bit) {
    sendMorseBit((value >> bit) & 0x01);
  }
}

uint8_t crc8(const uint8_t *data, size_t length) {
  uint8_t crc = 0;
  for (size_t i = 0; i < length; ++i) {
    crc ^= data[i];
    for (uint8_t bit = 0; bit < 8; ++bit) {
      crc = (crc & 0x80) ? (uint8_t)((crc << 1) ^ 0x07) : (uint8_t)(crc << 1);
    }
  }
  return crc;
}

void emitMorseCalibration() {
  Serial.println(F("MORSE CALIBRATION: 2 kHz envelope reference"));
  tone(ACOUSTIC_OUT, MORSE_CARRIER_HZ);
  delay(700);
  noTone(ACOUSTIC_OUT);
  Serial.println(F("Morse calibration complete"));
}

void sendMorsePacket(const char *payload) {
  const uint8_t length = (uint8_t)strlen(payload);
  if (length == 0 || length > 64) {
    Serial.println(F("ERROR: payload length out of range"));
    return;
  }

  uint8_t frame[66];
  frame[0] = length;
  for (uint8_t i = 0; i < length; ++i) frame[i + 1] = (uint8_t)payload[i];
  frame[length + 1] = crc8(frame, length + 1);

  Serial.print(F("MORSE TX: "));
  Serial.println(payload);
  Serial.print(F("Length: "));
  Serial.print(length);
  Serial.print(F(" | CRC-8: 0x"));
  Serial.println(frame[length + 1], HEX);

  tone(ACOUSTIC_OUT, MORSE_CARRIER_HZ);
  delay(800);
  noTone(ACOUSTIC_OUT);
  delay(100);

  for (uint8_t i = 0; i < length + 2; ++i) sendMorseByte(frame[i]);
  noTone(ACOUSTIC_OUT);
  Serial.println(F("Morse transmission complete"));
}

void readAndTransmitMorseOnce() {
  const float humidity = dht.readHumidity();
  const float temperature = dht.readTemperature();
  if (isnan(humidity) || isnan(temperature)) {
    Serial.println(F("ERROR: DHT22 read failed"));
    return;
  }

  char temperatureText[12];
  char humidityText[12];
  dtostrf(temperature, 1, 1, temperatureText);
  dtostrf(humidity, 1, 1, humidityText);

  char payload[32];
  snprintf(payload, sizeof(payload), "T:%s,H:%s", temperatureText, humidityText);
  sendMorsePacket(payload);
}

// Original Tonal FSK transmission retained for the Tonal Receiver mode.
#define FREQ_ZERO 1000
#define FREQ_ONE 2000
#define FREQ_START 3000
#define BIT_TONE_MS 50
#define BIT_GAP_MS 5

void sendTonalBit(bool bitValue) {
  tone(ACOUSTIC_OUT, bitValue ? FREQ_ONE : FREQ_ZERO);
  delay(BIT_TONE_MS);
  noTone(ACOUSTIC_OUT);
  delay(BIT_GAP_MS);
}

void sendTonalByte(uint8_t value) {
  for (int8_t bit = 7; bit >= 0; --bit) sendTonalBit((value >> bit) & 0x01);
}

void sendTonalPacket(const char *message) {
  tone(ACOUSTIC_OUT, FREQ_START);
  delay(200);
  noTone(ACOUSTIC_OUT);
  delay(100);
  for (const char *p = message; *p != '\\0'; ++p) sendTonalByte((uint8_t)*p);
  noTone(ACOUSTIC_OUT);
}

void readAndTransmitTonalOnce() {
  const float humidity = dht.readHumidity();
  const float temperature = dht.readTemperature();
  if (isnan(humidity) || isnan(temperature)) {
    Serial.println(F("ERROR: DHT22 read failed"));
    return;
  }
  char temperatureText[12], humidityText[12];
  dtostrf(temperature, 1, 1, temperatureText);
  dtostrf(humidity, 1, 1, humidityText);
  char payload[32];
  snprintf(payload, sizeof(payload), "T:%s,H:%s", temperatureText, humidityText);
  Serial.print(F("TONAL TX ONCE: "));
  Serial.println(payload);
  sendTonalPacket(payload);
  Serial.println(F("Tonal transmission complete"));
}

void setup() {
  Serial.begin(9600);
  pinMode(ACOUSTIC_OUT, OUTPUT);
  pinMode(TONAL_CALIBRATE_BUTTON, INPUT_PULLUP);
  pinMode(TONAL_READ_BUTTON, INPUT_PULLUP);
  pinMode(MORSE_CALIBRATE_BUTTON, INPUT_PULLUP);
  pinMode(MORSE_READ_BUTTON, INPUT_PULLUP);
  dht.begin();
  noTone(ACOUSTIC_OUT);

  Serial.println(F("AcousticRX dual-mode sketch ready."));
  Serial.println(F("Tonal: D4 calibrate / D5 read once."));
  Serial.println(F("Morse: D6 calibrate / D7 read once."));
}

void loop() {
  // Existing Tonal controls and behavior are retained unchanged.
  if (buttonPressed(TONAL_CALIBRATE_BUTTON)) {
    Serial.println(F("TONAL CALIBRATION: 3 kHz reference tone"));
    tone(ACOUSTIC_OUT, 3000);
    delay(700);
    noTone(ACOUSTIC_OUT);
    Serial.println(F("Tonal calibration complete"));
  }

  if (buttonPressed(TONAL_READ_BUTTON)) {
    readAndTransmitTonalOnce();
  }

  if (buttonPressed(MORSE_CALIBRATE_BUTTON)) emitMorseCalibration();
  if (buttonPressed(MORSE_READ_BUTTON)) readAndTransmitMorseOnce();
}
