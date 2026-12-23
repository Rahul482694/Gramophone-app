/*
 *     Copyright (C) 2026 Rahul Bishnoi
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     Gramophone is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package io.github.rahul482694.gramophone.logic.utils.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Reading a cloud row back into the account and file it belongs to.
 *
 * This is what stands between a delete and the wrong file, so every shape it can arrive in is
 * checked here: a plain file id, a Drive document id with colons inside it, and the ids that are not
 * cloud rows at all.
 */
class CloudDeleteTest {

    @Test
    fun readsAPixeldrainRow() {
        val target = CloudDelete.targetOf("cloud:acc-1:abc123")
        assertEquals("acc-1", target?.accountId)
        assertEquals("abc123", target?.fileId)
    }

    @Test
    fun keepsTheColonsInsideADriveDocumentId() {
        val target = CloudDelete.targetOf("cloud:acc-2:1AbCdEf:folder/1XyZ")
        assertEquals("acc-2", target?.accountId)
        assertEquals("1AbCdEf:folder/1XyZ", target?.fileId)
    }

    @Test
    fun refusesAnythingThatIsNotACloudRow() {
        assertNull(CloudDelete.targetOf(null))
        assertNull(CloudDelete.targetOf(""))
        assertNull(CloudDelete.targetOf("local:1234"))
        assertNull(CloudDelete.targetOf("cloud:"))
        assertNull(CloudDelete.targetOf("cloud:acc-1"))
        assertNull(CloudDelete.targetOf("cloud:acc-1:"))
    }
}
