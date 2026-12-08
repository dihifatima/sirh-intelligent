package ma.sirh.backend.controller;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.UUID;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

final class ControllerTestSupport {

    private ControllerTestSupport() {}

    static Class<?> returnTypeOf(Class<?> owner, String methodName) {
        Method method = Arrays.stream(owner.getMethods())
                .filter(m -> m.getName().equals(methodName))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Méthode introuvable : " + owner.getSimpleName() + "." + methodName));
        return method.getReturnType();
    }

    static Object sampleReturnOf(Class<?> owner, String methodName) {
        return sample(returnTypeOf(owner, methodName));
    }

    static Object serviceUnavailableFor(Class<?> owner, String methodName) {
        Class<?> type = returnTypeOf(owner, methodName);
        if (type == int.class || type == Integer.class) {

            return 503;
        }
        if (type == HttpStatus.class || type == HttpStatusCode.class) {
            return HttpStatus.SERVICE_UNAVAILABLE;
        }
        throw new IllegalArgumentException("Type de statut non géré : " + type);
    }

    static Object sample(Class<?> type) {
        if (type == UUID.class) return UUID.randomUUID();
        if (type == long.class || type == Long.class) return 42L;
        if (type == int.class || type == Integer.class) return 42;
        if (type == String.class) return "sample";
        return Mockito.mock(type);
    }
}
