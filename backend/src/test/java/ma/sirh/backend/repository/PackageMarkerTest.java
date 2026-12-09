package ma.sirh.backend.repository;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Test;

class PackageMarkerTest {

    @Test
    void constructor_isPrivate_andInstantiable() throws Exception {
        Constructor<PackageMarker> ctor = PackageMarker.class.getDeclaredConstructor();
        assertTrue(Modifier.isPrivate(ctor.getModifiers()));

        ctor.setAccessible(true);
        assertNotNull(ctor.newInstance());
    }

    @Test
    void class_isFinal() {
        assertTrue(Modifier.isFinal(PackageMarker.class.getModifiers()));
    }
}