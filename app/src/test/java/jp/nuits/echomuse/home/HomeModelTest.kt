package jp.nuits.echomuse.home

import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.ScreenStage
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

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
        assertEquals(listOf(Slot.LIGHT, Slot.MONITOR_LIGHT), Slot.entries.filterNot { it.sensor })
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
}
