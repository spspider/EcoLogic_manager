#if defined(USE_DNS_SERVER)
const byte DNS_PORT = 53;
DNSServer dnsServer;
#endif

extern char device_name[32];
char device_id[32];


#define NAPT 1000
#define NAPT_PORT 10

#define CONSOLE Serial
#define _PRINTF(a, ...) printf_P(PSTR(a), ##__VA_ARGS__)
#define CONSOLE_PRINTF CONSOLE._PRINTF
#define DEBUG_PRINTF CONSOLE_PRINTF

struct ip_addr *IPaddress;
uint32 uintaddress;

// ESP8266WebServer server(80); - defined in previous ino file

IPAddress apIP(192, 168, 4, 1);
IPAddress netMsk(255, 255, 255, 0);

/** Should I connect to WLAN asap? */
bool connect = false;

bool staReady = false;  // Don't connect right away

uint8_t status = WL_IDLE_STATUS;
uint8_t FreeWIFIid[5];
bool freeWIFIConnected = false;

// Static variables for non-blocking WiFi connection
static unsigned long connectStart = 0;
static bool connecting = false;
static char wifiAttempt = 0;
static uint8_t wifi_fail_count = 0;  // Consecutive failures; after threshold stay in AP-only mode
#define WIFI_FAIL_THRESHOLD 3

void connect_as_AccessPoint() {
  yield();
  Serial.print("Configuring access point...");
  WiFi.disconnect();
  WiFi.persistent(false);
  WiFi.mode(WIFI_AP);
  WiFi.softAPConfig(apIP, apIP, netMsk);
  char apName[40];
  int len = strlen(device_id);
  const char* shortId = (len > 6) ? &device_id[len - 6] : device_id;
  snprintf(apName, sizeof(apName), "%s%s", device_name, shortId);
  if (strlen(softAP_password) > 0 ? WiFi.softAP(apName, softAP_password) : WiFi.softAP(apName)) {
    Serial.println("AP started successfully.");
  } else {
    Serial.println("Failed to start AP.");
  }
  yield();
  Serial.print("AP IP address: ");
  Serial.println(WiFi.softAPIP());
  lastConnectTry = onesec = 0;
}

void connect_as_Client() {
  WiFi.disconnect();
  WiFi.mode(WIFI_STA);
  if (use_static_ip && strlen(static_ip) > 0) {
    IPAddress ip, gw, sn, d1, d2;
    ip.fromString(static_ip);
    gw.fromString(gateway);
    sn.fromString(subnet);
    if (strlen(dns1) > 0) {
      d1.fromString(dns1);
      if (strlen(dns2) > 0) {
        d2.fromString(dns2);
        WiFi.config(ip, gw, sn, d1, d2);
      } else {
        WiFi.config(ip, gw, sn, d1);
      }
    } else {
      d1 = gw;
      WiFi.config(ip, gw, sn, d1);
    }
  }
  WiFi.begin(ssid, strlen(password) > 0 ? password : nullptr);
  connecting = true;
  connectStart = millis();
  wifiAttempt = 0;
}

void connect_as_SoftAP() {
  WiFi.disconnect();
  WiFi.mode(WIFI_AP_STA);
  WiFi.softAPConfig(apIP, apIP, netMsk);
  char apName[40];
  int len = strlen(device_id);
  const char* shortId = (len > 6) ? &device_id[len - 6] : device_id;
  snprintf(apName, sizeof(apName), "%s%s", device_name, shortId);
  strlen(softAP_password) > 0 ? WiFi.softAP(apName, softAP_password) : WiFi.softAP(apName);
  if (use_static_ip && strlen(static_ip) > 0) {
    IPAddress ip, gw, sn, d1, d2;
    ip.fromString(static_ip);
    gw.fromString(gateway);
    sn.fromString(subnet);
    if (strlen(dns1) > 0) {
      d1.fromString(dns1);
      if (strlen(dns2) > 0) {
        d2.fromString(dns2);
        WiFi.config(ip, gw, sn, d1, d2);
      } else {
        WiFi.config(ip, gw, sn, d1);
      }
    } else {
      d1 = gw;
      WiFi.config(ip, gw, sn, d1);
    }
  }
  WiFi.begin(ssid, strlen(password) > 0 ? password : nullptr);
  connecting = true;
  connectStart = millis();
  wifiAttempt = 0;
}

void captive_setup() {  // starting void
#if defined(USE_DNS_SERVER)
  dnsServer.setTTL(0);
  dnsServer.setErrorReplyCode(DNSReplyCode::NoError);
  dnsServer.start(DNS_PORT, "*", apIP);
#endif
  Captive_server_init();
  connect = true;
  server_init();
  server.begin();
}

// Non-blocking WiFi connection
void connectWifi(char ssid_that[32], char password_that[32]) {
  if (!connecting) {
    if (wifi_mode == 1) {
      Serial.println("WiFi mode: Client");
      connect_as_Client();
    } else if (wifi_mode == 2) {
      Serial.println("WiFi mode: AP");
      connect_as_AccessPoint();
      return;
    } else {
      Serial.println("WiFi mode: AP+Client");
      connect_as_SoftAP();
    }
    return;
  }
  
  if (connecting) {
    if (WiFi.status() == WL_CONNECTED) {
      connecting = false;
      Serial.println("\nWiFi connected!");
      // Disable AP only if mode is Client-only (wifi_mode == 1)
      if (WiFi.getMode() == WIFI_AP_STA && wifi_mode == 1) {
        WiFi.mode(WIFI_STA);
        Serial.println("AP disabled, switched to STA mode");
      }
    } else if (millis() - connectStart > 500) {
      wifiAttempt++;
      connectStart = millis();
      Serial.print(".");
      if (wifiAttempt >= 50) {
        connecting = false;
        wifi_fail_count++;
        Serial.println("WiFi timeout, fail count: " + String(wifi_fail_count));
        connect_as_AccessPoint();
      }
    }
  }
}

void relayRouter() {
  if (router != 255) {
    pinMode(router, OUTPUT);
    digitalWrite(router, digitalRead(router) ^ 1);
    Serial.println("Router relay state:" + String(digitalRead(router), DEC));
  }
}

void captive_loop() {
  if (connect) {
    status = WL_IDLE_STATUS;
    connect = false;
    Serial.println("connect: true");
    if (load_ssid_pass()) {
      Serial.println("SSID loaded");
      connectWifi(ssid, password);
    } else {
      connect_as_AccessPoint();
    }
  }
  
  // Continue WiFi connection process if in progress
  if (connecting) {
    connectWifi(ssid, password);
  }
  
#if defined(USE_PUBSUBCLIENT)
  if (try_MQTT_access) {
    if (IOT_Manager_loop) {
      loop_IOTManager();
    }
  }
#endif
  uint8_t s = (uint8_t)WiFi.status();
  if (onesec >= lastConnectTry + 30) {
    if ((WiFi.getMode() == WIFI_AP) && (wifi_softap_get_station_num() == 0)) {
      if (wifi_fail_count >= WIFI_FAIL_THRESHOLD) {
        static uint8_t ap_wait_cycles = 0;
        if (++ap_wait_cycles >= 10) {  // 10 x 30s = ~5 min before retry
          ap_wait_cycles = 0;
          wifi_fail_count = 0;
          Serial.println("Periodic WiFi retry after AP-only period");
          connect = true;
        } else {
          Serial.print("WiFi unstable, AP-only, retry in ");
          Serial.print(10 - ap_wait_cycles);
          Serial.println(" cycles");
        }
        lastConnectTry = onesec = 0;
        return;
      }
      WiFi.disconnect();
      Serial.println("Connecting as Wifi client due AP not connected");
      connect = true; //calling connection as WIFI client
      lastConnectTry = onesec = 0;
#if defined(USE_DNS_SERVER)
      dnsServer.enableForwarder(myHostname, WiFi.dnsIP(0));
      if (dnsServer.isDNSSet()) {
        CONSOLE_PRINTF("  Forward other lookups to DNS: %s\r\n", dnsServer.getDNS().toString().c_str());
      }
#endif
      return;
    } else if (wifi_mode == 1 && WiFi.getMode() == WIFI_STA &&
               (WiFi.status() == WL_DISCONNECTED || WiFi.status() == WL_IDLE_STATUS)) {
      // STA-only mode: lightweight reconnect, no heap allocation, no AP fallback
      Serial.println("STA disconnected, lightweight reconnect");
      WiFi.reconnect();
      lastConnectTry = onesec = 0;
      return;
    } else if ((wifi_softap_get_station_num() == 0) && ((WiFi.status() == WL_DISCONNECTED) || (WiFi.status() == WL_IDLE_STATUS) || (WiFi.status() == WL_NO_SSID_AVAIL))) {
      WiFi.disconnect();
      Serial.println("Connecting as AP, due WL_DISCONNECTED");
      lastConnectTry = onesec = 0;
      wifi_fail_count++;
      connect_as_AccessPoint();
      relayRouter();
      internet = false;
      try_MQTT_access = false;
      return;
    } else if (!internet && geo_enable) {
      Serial.println("Status WIFI: " + String(WiFi.status()));
    } else if ((WiFi.getMode() == WIFI_AP) && (wifi_softap_get_station_num() != 0)) {
      Serial.print("stations connected as AP:");
      Serial.println(wifi_softap_get_station_num());
    }
    lastConnectTry = onesec = 0;
  }
  if (status != s) {  // WLAN status change
    Serial.print("Status: ");
    Serial.println(s);
    status = s;
    if (s == WL_CONNECTED) {
      wifi_fail_count = 0;  // Reset on successful connection
      try_MQTT_access = true;
      /* Just connected to WLAN */
      Serial.println("Connected to ");
      Serial.println(ssid);
      Serial.print("IP address: ");
      Serial.println(WiFi.localIP());
      server.send(200, "text/plain", toStringIp(WiFi.localIP()));
      save_wifiList(ssid, password);
      yield();  // Feed watchdog
      httpUpdater.setup(&server);  // setupOTA

      // Setup MDNS responder
      if (!MDNS.begin(myHostname)) {
        Serial.println("Error setting up MDNS responder!");
      } else {
        Serial.println("mDNS responder started");
        MDNS.addService("http", "tcp", 80);
      }
      yield();
#if defined(USE_ARDUINO_CLIENT_ECOLOGIC_SERVER)
      uploadConfig_ecologicclient();
      Serial.println("[DEBUG] uploadConfig done");
      yield();
 #endif
      
      if (geo_enable) {
        Serial.println("[DEBUG] Starting geo...");
        sendLocationData();
        Serial.println("[DEBUG] Geo done");
      }
      yield();
      
#if defined(timerAlarm)
      Serial.println("[DEBUG] Starting alarm...");
      setup_alarm();
      Serial.println("[DEBUG] Alarm done");
      setup_pin_changes();  // Initialize pin change interrupt detection
      Serial.println("[DEBUG] Pin changes detector initialized");
      yield();
#endif
#ifdef use_telegram
      Serial.println("[DEBUG] Starting telegram...");
      setup_telegram();
      Serial.println("[DEBUG] Telegram done");
      yield();
#endif
      Serial.println("[DEBUG] All init complete!");
    } else if (s == WL_NO_SSID_AVAIL) {
      internet = false;
      try_MQTT_access = false;
      WiFi.disconnect();
      Serial.println("Connecting as AP, due WL_NO_SSID_AVAIL");
      wifi_fail_count++;
      connect_as_AccessPoint();
      relayRouter();
    }
#if defined(timerAlarm)
    setup_alarm();
    setup_pin_changes();  // Initialize pin change interrupt detection
#endif
  }
  if (s == WL_CONNECTED) {
    MDNS.update();
  }

#if defined(USE_DNS_SERVER)
  dnsServer.processNextRequest();
#endif
  server.handleClient();

  // WiFi connection event
  if (WiFi.status() == WL_CONNECTED) {
#if defined(USE_PICOMQTT)
    static bool mqtt_started = false;
    if (!mqtt_started) {
      setup_picoMqtt();
      mqtt_started = true;
    }
#endif

  }
}

// Non-blocking geolocation with rate limiting
void sendLocationData() {
  
  static unsigned long lastGeoCheck = 0;
  static bool firstRun = true;
  // Skip on first connection to avoid watchdog reset
  if (firstRun) {
    lastGeoCheck = millis();
    firstRun = false;
    return;
  }
  if (millis() - lastGeoCheck > 300000) { // Check every 5 min
    yield();  // Feed watchdog before blocking call
    String pos = getHttp("api.2ip.ua/geo.json?ip=");
    yield();  // Feed watchdog after blocking call
    if (pos != "fail") {
      internet = true;
      saveCommonFiletoJson("ip_gps", pos, 1);
      sendEmail(pos);
    } else {
      internet = false;
      Serial.println("Internet connection failed");
    }
    lastGeoCheck = millis();
  }
}