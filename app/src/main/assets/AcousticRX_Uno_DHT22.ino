#include <DHT.h>

// AcousticRX - Arduino Uno R3 + DHT22
// Passive FSK acoustic telemetry. No automatic or continuous transmission.
// Press the physical CALIBRATE button to emit a 3 kHz reference tone.
// Press the physical READ ONCE button to send exactly one sensor packet.

#define DHTPIN 2
#define DHTTYPE DHT22
#define ACOUSTIC_OUT 9
#define CALIBRATE_BUTTON 4
#define READ_ONCE_BUTTON 5

#define FREQ_ZERO 1000
#define FREQ_ONE 2000
#define FREQ_START 3000
#define BIT_TONE_MS 50
#define BIT_GAP_MS 5

DHT dht(DHTPIN, DHTTYPE);

bool buttonPressed(uint8_t pin) {
  if (digitalRead(pin) != LOW) return false;
  delay(25);                         // debounce
  if (digitalRead(pin) != LOW) return false;
  while (digitalRead(pin) == LOW) delay(1);
  delay(25);                         // release debounce
  return true;
}

void sendBit(bool bitValue) {
  tone(ACOUSTIC_OUT, bitValue ? FREQ_ONE : FREQ_ZERO);
  delay(BIT_TONE_MS);
  noTone(ACOUSTIC_OUT);
  delay(BIT_GAP_MS);
}

void sendByte(uint8_t value) {
  for (int8_t bit = 7; bit >= 0; --bit) {
    sendBit((value >> bit) & 0x01);
  }
}

void sendPacket(const char *message) {
  tone(ACOUSTIC_OUT, FREQ_START);
  delay(200);
  noTone(ACOUSTIC_OUT);
  delay(100);

  for (const char *p = message; *p != '\0'; ++p) {
    sendByte((uint8_t)*p);
  }
  noTone(ACOUSTIC_OUT);
}

void emitCalibrationTone() {
  Serial.println(F("CALIBRATION: 3 kHz reference tone"));
  tone(ACOUSTIC_OUT, FREQ_START);
  delay(700);
  noTone(ACOUSTIC_OUT);
  Serial.println(F("Calibration tone complete"));
}

void readAndTransmitOnce() {
  const float humidity = dht.readHumidity();
  const float temperature = dht.readTemperature();

  if (isnan(humidity) || isnan(temperature)) {
    Serial.println(F("ERROR: DHT22 read failed"));
    return;
  }

  // AVR printf on the Uno is built without floating-point formatting,
  // so snprintf("%.1f") prints '?' instead of the sensor values.
  char temperatureText[12];
  char humidityText[12];
  dtostrf(temperature, 1, 1, temperatureText);
  dtostrf(humidity, 1, 1, humidityText);

  char payload[32];
  snprintf(payload, sizeof(payload), "T:%s,H:%s", temperatureText, humidityText);
  Serial.print(F("TX ONCE: "));
  Serial.println(payload);
  sendPacket(payload);
  Serial.println(F("Transmission complete"));
}

void setup() {
  Serial.begin(9600);

  pinMode(ACOUSTIC_OUT, OUTPUT);
  pinMode(CALIBRATE_BUTTON, INPUT_PULLUP);
  pinMode(READ_ONCE_BUTTON, INPUT_PULLUP);

  dht.begin();
  noTone(ACOUSTIC_OUT);

  Serial.println(F("AcousticRX ready."));
  Serial.println(F("D4 = physical CALIBRATE; D5 = physical READ ONCE."));
  Serial.println(F("No transmission occurs until a button is pressed."));
}

void loop() {
  // Each press is handled once. The sketch never polls/transmits sensor data
  // automatically; the READ ONCE button is the only packet trigger.
  if (buttonPressed(CALIBRATE_BUTTON)) {
    emitCalibrationTone();
  }

  if (buttonPressed(READ_ONCE_BUTTON)) {
    readAndTransmitOnce();
  }
}
