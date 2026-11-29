package com.cruiseportal;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;

/**
 * Selects the field that a Bean Validation error reports (TDD §2.2, ARC-12.1).
 * The error names one field: the first invalid field in the declaration order of the request record.
 * A field of a nested record follows the position of its parent field. The reported name stops at a list index,
 * as the JSON parse errors do.
 */
public final class RequestValidation {
    private RequestValidation() {
    }

    /** Returns the reported field of a request-body validation failure, or null when no field is invalid. */
    public static String firstInvalidField(MethodArgumentNotValidException failure) {
        return firstInvalidField(failure.getParameter().getParameterType(),
                failure.getBindingResult().getFieldErrors().stream().map(FieldError::getField).toList());
    }

    static String firstInvalidField(Class<?> requestType, Collection<String> paths) {
        String first = null;
        List<Integer> firstOrder = null;
        for (String path : paths) {
            List<Integer> order = declarationOrder(requestType, path);
            if (firstOrder == null || compare(order, firstOrder) < 0) {
                first = path;
                firstOrder = order;
            }
        }
        return first == null ? null : reportedName(first);
    }

    private static List<Integer> declarationOrder(Class<?> requestType, String path) {
        var order = new ArrayList<Integer>();
        Type current = requestType;
        for (String segment : path.split("\\.")) {
            String name = segment.replaceAll("\\[.*]$", "");
            Class<?> type = rawType(current);
            RecordComponent[] components = type == null ? null : type.getRecordComponents();
            int index = Integer.MAX_VALUE;
            Type next = null;
            if (components != null) {
                for (int i = 0; i < components.length; i++) {
                    if (components[i].getName().equals(name)) {
                        index = i;
                        next = elementType(components[i].getGenericType(), segment.endsWith("]"));
                        break;
                    }
                }
            }
            order.add(index);
            if (next == null) {
                break;
            }
            current = next;
        }
        return order;
    }

    private static Type elementType(Type type, boolean indexed) {
        if (indexed && type instanceof ParameterizedType parameterized
                && parameterized.getActualTypeArguments().length == 1) {
            return parameterized.getActualTypeArguments()[0];
        }
        return type;
    }

    private static Class<?> rawType(Type type) {
        if (type instanceof Class<?> raw) {
            return raw;
        }
        if (type instanceof ParameterizedType parameterized && parameterized.getRawType() instanceof Class<?> raw) {
            return raw;
        }
        return null;
    }

    private static int compare(List<Integer> left, List<Integer> right) {
        for (int i = 0; i < Math.min(left.size(), right.size()); i++) {
            int result = Integer.compare(left.get(i), right.get(i));
            if (result != 0) {
                return result;
            }
        }
        return Integer.compare(left.size(), right.size());
    }

    private static String reportedName(String path) {
        var parts = new ArrayList<String>();
        for (String segment : path.split("\\.")) {
            int index = segment.indexOf('[');
            parts.add(index < 0 ? segment : segment.substring(0, index));
            if (index >= 0) {
                break;
            }
        }
        return String.join(".", parts);
    }
}
