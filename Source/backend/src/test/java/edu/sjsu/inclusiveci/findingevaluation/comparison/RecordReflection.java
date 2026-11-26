package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;

/** Test helper: rebuilds a record through its canonical constructor with one component replaced. */
final class RecordReflection {
  private RecordReflection() {}

  /**
   * Returns a new record equal to {@code original} except that component {@code name} is {@code
   * value}. Exceptions thrown by the compact constructor are rethrown unwrapped.
   */
  @SuppressWarnings("unchecked")
  static <R extends Record> R with(R original, String name, Object value) {
    RecordComponent[] components = original.getClass().getRecordComponents();
    Object[] args = new Object[components.length];
    boolean found = false;
    for (int i = 0; i < components.length; i++) {
      if (components[i].getName().equals(name)) {
        args[i] = value;
        found = true;
      } else {
        args[i] = get(original, components[i]);
      }
    }
    if (!found) {
      throw new AssertionError(original.getClass().getSimpleName() + " has no component " + name);
    }
    Class<?>[] types =
        Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new);
    try {
      Constructor<?> ctor = original.getClass().getDeclaredConstructor(types);
      ctor.setAccessible(true);
      return (R) ctor.newInstance(args);
    } catch (InvocationTargetException e) {
      if (e.getCause() instanceof RuntimeException re) {
        throw re;
      }
      throw new AssertionError(e.getCause());
    } catch (ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }

  static Object get(Record record, String name) {
    for (RecordComponent component : record.getClass().getRecordComponents()) {
      if (component.getName().equals(name)) {
        return get(record, component);
      }
    }
    throw new AssertionError(record.getClass().getSimpleName() + " has no component " + name);
  }

  private static Object get(Record record, RecordComponent component) {
    try {
      return component.getAccessor().invoke(record);
    } catch (ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }
}
