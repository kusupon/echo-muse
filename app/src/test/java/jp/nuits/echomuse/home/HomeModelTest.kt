package jp.nuits.echomuse.home

import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.ScreenStage
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime

class HomeModelTest {
    private val ids = mapOf(Slot.TEMPERATURE to "sensor.room", Slot.HUMIDITY to "sensor.humidity")

    @Test fun onlyExplicitEntitySubscriptionsAndSafeEndpointsAreAccepted() {
        val config = HomeConfig.parse("wss://ha.test:8123/prefix/api/websocket/", ids)
        assertEquals("https://ha.test:8123/prefix/api/websocket", config.endpoint)
        assertEquals(config, HomeConfig.parse("https://ha.test:8123/prefix", ids + (Slot.LIGHT to " ")))
        listOf("", "ws://ha.test", "http://ha.test", "https://ha.test/?key=a", "https://user:pass@ha.test", "https://ha.test/#fragment")
            .forEach { assertThrows(IllegalArgumentException::class.java) { HomeConfig.parse(it, ids) } }
        for (invalid in listOf("", "sensor.room", "light.*", "light.", "light.a.b", "light.a,b")) {
            assertThrows(IllegalArgumentException::class.java) {
                HomeConfig.parse("https://ha.test", mapOf(Slot.LIGHT to invalid))
            }
        }
        assertTrue(Slot.MONITOR_LIGHT.accepts("switch.bedroom"))
    }

    @Test fun sparseUpdatesKeepOnlyConfiguredEntitiesAndUnits() {
        val initial = HomeState(HomeConfig.parse("https://ha.test", ids)).merge(JSONObject("""
            {"a":{"sensor.room":{"s":"21.1","a":{"unit_of_measurement":"°C"}},
            "sensor.humidity":{"s":"51","a":{"unit_of_measurement":"%","extra":"ignore"}},
            "light.other":{"s":"on"}}}
        """))
        assertEquals(ids.values.toSet(), initial.entities.keys)
        val next = initial.merge(JSONObject("""
            {"c":{"sensor.room":{"+":{"s":"22.5"}},"sensor.humidity":{"+":{"s":"unavailable"}}}}
        """))
        assertEquals(Entity("22.5", "°C"), next.entities["sensor.room"])
        assertEquals("21.1", initial.entities["sensor.room"]!!.state)
        assertFalse(next.entities["sensor.humidity"]!!.available)
        val end = next.merge(JSONObject("""
            {"c":{"sensor.room":{"-":{"a":["unit_of_measurement"]}}},"r":["sensor.humidity"]}
        """))
        assertEquals(mapOf("sensor.room" to Entity("22.5")), end.entities)
    }

    @Test fun onlyTwoIndependentLightsAreShown() {
        assertEquals(listOf(Slot.LIGHT, Slot.MONITOR_LIGHT), Slot.entries.filter { it.light })
        val config = HomeConfig.parse("https://ha.test", mapOf(
            Slot.LIGHT to "light.room", Slot.MONITOR_LIGHT to "light.monitor"))
        val state = HomeState(config).merge(JSONObject("""
            {"a":{"light.room":{"s":"on","a":{"brightness":201}},"light.monitor":{"s":"off"}}}
        """))
        val monitorId = config.ids.getValue(Slot.MONITOR_LIGHT)
        val message = state.entities.getValue(monitorId).powerCommand(monitorId)!!
        assertEquals("light.monitor", message.getJSONObject("target").getString("entity_id"))
        assertEquals("turn_on", message.getString("service"))
        assertTrue(state.entities.getValue("light.room").on)
        assertEquals(state, state.merge(JSONObject("""
            {"c":{"light.room":{"+":{"a":{"brightness":160}}}}}
        """)))
    }

    @Test fun onlyKnownPowerStatesAndLightOrSwitchDomainsCanBeControlled() {
        val monitor = Entity("on")
        assertEquals("turn_off", monitor.powerCommand("switch.monitor")!!.getString("service"))
        for (state in listOf("unknown", "unavailable", "", "unrecognized")) {
            assertNull(Entity(state).powerCommand("light.room"))
        }
        assertNull(monitor.powerCommand("sensor.room"))
        assertFalse(Slot.MONITOR_LIGHT.accepts("sensor.room"))
    }

    @Test fun savedAppearanceIsIndependentPerSlotAndOldSettingsAreReadable() {
        val old = JSONObject("""{"url":"https://ha.test","TEMPERATURE":"sensor.room"}""")
        val plain = HomeConfig.fromJson(old)
        assertTrue(plain.icons.isEmpty() && plain.units.isEmpty())
        val changed = plain.copy(
            icons = mapOf(Slot.LIGHT to ButtonIcon.PLUG, Slot.MONITOR_LIGHT to ButtonIcon.DESK),
            units = mapOf(Slot.TEMPERATURE to "°F", Slot.CO2 to "", Slot.HUMIDITY to "%RH"),
        )
        assertEquals(changed, HomeConfig.fromJson(JSONObject(changed.toJson().toString())))
        assertEquals(plain.endpoint, changed.endpoint)
        assertEquals(plain.ids, changed.ids)
    }

    @Test fun unitConversionsPreserveAutomaticAndCustomLabels() {
        val temperature = Entity("23.5", "°C")
        assertEquals("74.3" to "°F", sensorReading(Slot.TEMPERATURE, temperature, "°F"))
        assertEquals("0" to "°C", sensorReading(Slot.TEMPERATURE, Entity("32", "°F"), "°C"))
        assertEquals("296.65" to "K", sensorReading(Slot.TEMPERATURE, temperature, "K"))
        assertEquals("23.5" to "°C", sensorReading(Slot.TEMPERATURE, temperature, null))
        assertEquals("23.5" to "", sensorReading(Slot.TEMPERATURE, temperature, ""))
        assertEquals("23.5" to "度", sensorReading(Slot.TEMPERATURE, temperature, "度"))
        assertEquals("510" to "‰", sensorReading(Slot.HUMIDITY, Entity("51", "%"), "‰"))
        assertEquals("0.128" to "%", sensorReading(Slot.CO2, Entity("1280", "ppm"), "%"))
        assertEquals("420000" to "ppb", sensorReading(Slot.CO2, Entity("420"), "ppb"))
        assertEquals("21" to "W", sensorReading(Slot.TEMPERATURE, Entity("21", "W"), "°F"))
    }

    @Test fun nameAndIdSearchPreferMatchingSensorTypes() {
        val option = EntityOption("sensor.office_temp", "書斎の室温", "°C", "temperature")
        assertTrue(option.matches("書斎"))
        assertTrue(option.matches("OFFICE"))
        assertFalse(option.matches("廊下"))
        assertTrue(option.preferred(Slot.TEMPERATURE))
        assertFalse(option.preferred(Slot.HUMIDITY))
        assertFalse(Slot.LIGHT.accepts(option.id))
    }

    @Test fun pairedCallsAlwaysReturnToStandbyAndKeepSetupPriority() {
        val standby = EchoMuseUiState(hasSdkToken = true, isPaired = true)
        for (phase in CallPhase.entries.filterNot { it == CallPhase.IDLE }) {
            val call = standby.copy(callPhase = phase)
            assertEquals(ScreenStage.CALL, call.effectiveStage)
            assertEquals(ScreenStage.STANDBY, call.copy(callPhase = CallPhase.IDLE).effectiveStage)
        }
        assertEquals(ScreenStage.SETUP, standby.copy(isPaired = false).effectiveStage)
        assertEquals(ScreenStage.STANDBY, standby.copy(suspendedVmId = "vm").effectiveStage)
    }

    @Test fun calendarAndWeatherSlotsParseAndSelectUpcomingEvents() {
        assertTrue(Slot.CALENDAR.accepts("calendar.family"))
        assertFalse(Slot.CALENDAR.accepts("light.family"))
        assertTrue(Slot.WEATHER.accepts("weather.home"))
        assertFalse(Slot.WEATHER.accepts("sensor.weather"))

        val config = HomeConfig.parse("https://ha.test", mapOf(
            Slot.CALENDAR to "calendar.family",
            Slot.WEATHER to "weather.home",
        ))
        val merged = HomeState(config).merge(JSONObject("""
            {"a":{"weather.home":{"s":"partlycloudy","a":{"temperature":12.4,"temperature_unit":"°C"}}}}
        """))
        val weather = merged.entities.getValue("weather.home")
        assertEquals("partlycloudy", weather.state)
        assertEquals(12.4, weather.temperature!!, 0.001)
        assertEquals("°C", weather.temperatureUnit)
        assertEquals("晴れ時々曇り", weatherLabel(weather.state))

        val rawEvents = parseCalendarEvents(JSONObject("""
            {"response":{"calendar.family":{"events":[
                {"start":"2026-12-24T17:00:00+09:00","end":"2026-12-24T18:00:00+09:00","summary":"昨日の予定"},
                {"start":"2026-12-25T17:00:00+09:00","end":"2026-12-25T18:00:00+09:00","summary":"終了済み"},
                {"start":"2026-12-25T19:00:00+09:00","end":"2026-12-25T19:45:00+09:00","summary":"夕食の買い出し","location":"スーパー"},
                {"start":"2026-12-25T21:00:00+09:00","end":"2026-12-25T22:00:00+09:00","summary":"オンライン通話"},
                {"start":"2026-12-26","end":"2026-12-27","summary":"燃えるゴミの日"}
            ]}}}
        """), "calendar.family")
        val now = ZonedDateTime.parse("2026-12-25T18:40:00+09:00")
        val upcoming = selectUpcomingEvents(rawEvents, now, limit = 4)
        assertEquals(4, upcoming.size)
        assertEquals("夕食の買い出し", upcoming[0].summary)
        assertEquals("あと20分", upcoming[0].badge)
        assertEquals("19:00 – 19:45", upcoming[0].timeRange)
        assertEquals("スーパー", upcoming[0].location)
        assertTrue(upcoming[0].urgent)
        assertFalse(upcoming[0].ended)
        assertEquals("オンライン通話", upcoming[1].summary)
        assertEquals("21:00", upcoming[1].shortTime)
        assertFalse(upcoming[1].ended)
        assertEquals("終了済み", upcoming[2].summary)
        assertEquals("終了", upcoming[2].badge)
        assertTrue(upcoming[2].ended)
        assertEquals("燃えるゴミの日", upcoming[3].summary)
        assertEquals("明日", upcoming[3].shortTime)
        assertFalse(upcoming[3].ended)

        val forecast = parseDailyForecast(JSONObject("""
            {"response":{"weather.home":{"forecast":[{"temperature":14.2,"templow":3.0,"precipitation_probability":20}]}}}
        """), "weather.home")
        assertEquals(WeatherForecast(14.2, 3.0, 20), forecast)
    }

    @Test fun multipleCalendarsAreMergedSortedAndDeduplicated() {
        assertTrue(Slot.CALENDAR.accepts("calendar.personal, calendar.work"))
        assertFalse(Slot.CALENDAR.accepts("calendar.personal, light.room"))
        val config = HomeConfig.parse("https://ha.test", mapOf(
            Slot.CALENDAR to " calendar.personal , calendar.work , calendar.personal ",
            Slot.WEATHER to "weather.home",
        ))
        assertEquals(listOf("calendar.personal", "calendar.work"), config.calendarIds())
        assertEquals(listOf("calendar.personal", "calendar.work", "weather.home"), config.allEntityIds())
        assertEquals(config, HomeConfig.fromJson(JSONObject(config.toJson().toString())))

        val merged = parseCalendarEvents(JSONObject("""
            {"response":{
                "calendar.personal":{"events":[
                    {"start":"2026-12-25T20:00:00+09:00","end":"2026-12-25T21:00:00+09:00","summary":"家族の夕食"},
                    {"start":"2026-12-25T19:00:00+09:00","end":"2026-12-25T19:30:00+09:00","summary":"共有ミーティング"}
                ]},
                "calendar.work":{"events":[
                    {"start":"2026-12-25T19:00:00+09:00","end":"2026-12-25T19:30:00+09:00","summary":"共有ミーティング"},
                    {"start":"2026-12-25T19:30:00+09:00","end":"2026-12-25T20:00:00+09:00","summary":"リリース確認"}
                ]}
            }}
        """), config.calendarIds())
        val now = ZonedDateTime.parse("2026-12-25T18:40:00+09:00")
        val upcoming = selectUpcomingEvents(merged, now, limit = 3)
        assertEquals(listOf("共有ミーティング", "リリース確認", "家族の夕食"), upcoming.map { it.summary })
    }
}
