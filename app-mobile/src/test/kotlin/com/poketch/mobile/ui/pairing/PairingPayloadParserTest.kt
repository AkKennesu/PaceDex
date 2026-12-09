package com.poketch.mobile.ui.pairing

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PairingPayloadParserTest {

    @Test
    fun parsesUriWithNodeIdAndEncodedName() {
        val parsed = PairingPayloadParser.parse(
            "poketch://pair?nodeId=abc-123&name=Pok%C3%A9tch%20Watch"
        )

        assertThat(parsed.nodeId).isEqualTo("abc-123")
        assertThat(parsed.watchName).isEqualTo("Pokétch Watch")
    }

    @Test
    fun parsesQueryOnlyPayload() {
        val parsed = PairingPayloadParser.parse("nodeId=xyz&name=Trainer%27s%20Watch")

        assertThat(parsed.nodeId).isEqualTo("xyz")
        assertThat(parsed.watchName).isEqualTo("Trainer's Watch")
    }

    @Test
    fun fallsBackToDefaultNameWhenNameMissing() {
        val parsed = PairingPayloadParser.parse("poketch://pair?nodeId=node-1")

        assertThat(parsed.nodeId).isEqualTo("node-1")
        assertThat(parsed.watchName).isEqualTo("Pokétch Watch")
    }

    @Test
    fun treatsRawNodeIdAsNodeId() {
        val parsed = PairingPayloadParser.parse("  raw-node-id  ")

        assertThat(parsed.nodeId).isEqualTo("raw-node-id")
        assertThat(parsed.watchName).isEqualTo("Pokétch Watch")
    }

    @Test
    fun blankPayloadYieldsNoNodeId() {
        val parsed = PairingPayloadParser.parse("   ")

        assertThat(parsed.nodeId).isNull()
        assertThat(parsed.watchName).isEqualTo("Pokétch Watch")
    }

    @Test
    fun nodeIdLookupIsCaseInsensitive() {
        val parsed = PairingPayloadParser.parse("poketch://pair?NODEID=case-test&NAME=Watch")

        assertThat(parsed.nodeId).isEqualTo("case-test")
        assertThat(parsed.watchName).isEqualTo("Watch")
    }
}
