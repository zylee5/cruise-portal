package com.cruiseportal.staffaccess;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

/**
 * Strict Jackson deserializers shared by staff administration MVC request records.
 * Reject type coercions (such as numbers for strings or floats for integers) and distinguish explicit JSON nulls
 * from absent properties. Public within the staffaccess module only.
 */
public final class StaffJson {
    private static final String UUID_PATTERN = "[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";

    private StaffJson() {}

    /** Accepts a JSON string only; rejects explicit JSON null and non-string tokens. Absent maps to null. */
    public static final class StrictString extends ValueDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                return (String) context.handleUnexpectedToken(String.class, parser);
            }
            return parser.getString();
        }

        @Override
        public String getNullValue(DeserializationContext context) {
            return (String) context.handleUnexpectedToken(String.class, context.getParser());
        }

        @Override
        public Object getAbsentValue(DeserializationContext context) {
            return null;
        }
    }

    /** Accepts a JSON string or explicit JSON null; rejects non-string tokens. */
    public static final class StrictNullableString extends ValueDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() == JsonToken.VALUE_NULL) {
                return null;
            }
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                return (String) context.handleUnexpectedToken(String.class, parser);
            }
            return parser.getString();
        }
    }

    /**
     * Distinguishes an absent property (null), an explicit JSON null (Optional.empty()), and a JSON string
     * (Optional.of(value)); rejects non-string tokens.
     */
    public static final class PresentString extends ValueDeserializer<Optional<String>> {
        @Override
        public Optional<String> deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                context.handleUnexpectedToken(String.class, parser);
                return Optional.empty();
            }
            return Optional.of(parser.getString());
        }

        @Override
        public Optional<String> getNullValue(DeserializationContext context) {
            return Optional.empty();
        }

        @Override
        public Object getAbsentValue(DeserializationContext context) {
            return null;
        }
    }

    /** Accepts a JSON boolean only; rejects explicit JSON null and non-boolean tokens. Absent maps to null. */
    public static final class StrictBoolean extends ValueDeserializer<Boolean> {
        @Override
        public Boolean deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_TRUE && parser.currentToken() != JsonToken.VALUE_FALSE) {
                return (Boolean) context.handleUnexpectedToken(Boolean.class, parser);
            }
            return parser.getBooleanValue();
        }

        @Override
        public Boolean getNullValue(DeserializationContext context) {
            return (Boolean) context.handleUnexpectedToken(Boolean.class, context.getParser());
        }

        @Override
        public Object getAbsentValue(DeserializationContext context) {
            return null;
        }
    }

    /** Accepts an integer JSON number in long range only; rejects floats, strings, and explicit null. */
    public static final class StrictLong extends ValueDeserializer<Long> {
        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT) {
                return (Long) context.handleUnexpectedToken(Long.class, parser);
            }
            return parser.getLongValue();
        }

        @Override
        public Long getNullValue(DeserializationContext context) {
            return (Long) context.handleUnexpectedToken(Long.class, context.getParser());
        }

        @Override
        public Object getAbsentValue(DeserializationContext context) {
            return null;
        }
    }

    /** Accepts an integer JSON number in int range only; rejects floats, strings, and explicit null. */
    public static final class StrictInt extends ValueDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT) {
                return (Integer) context.handleUnexpectedToken(Integer.class, parser);
            }
            long value = parser.getLongValue();
            if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                return (Integer) context.handleUnexpectedToken(Integer.class, parser);
            }
            return (int) value;
        }

        @Override
        public Integer getNullValue(DeserializationContext context) {
            return (Integer) context.handleUnexpectedToken(Integer.class, context.getParser());
        }

        @Override
        public Object getAbsentValue(DeserializationContext context) {
            return null;
        }
    }

    /** Accepts a strict canonical UUID string only; rejects explicit JSON null and non-strings. */
    public static final class StrictUuid extends ValueDeserializer<UUID> {
        @Override
        public UUID deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                return (UUID) context.handleUnexpectedToken(UUID.class, parser);
            }
            String value = parser.getString();
            if (!value.matches(UUID_PATTERN)) {
                return (UUID) context.handleWeirdStringValue(UUID.class, value, "Invalid UUID");
            }
            return UUID.fromString(value);
        }

        @Override
        public UUID getNullValue(DeserializationContext context) {
            return (UUID) context.handleUnexpectedToken(UUID.class, context.getParser());
        }

        @Override
        public Object getAbsentValue(DeserializationContext context) {
            return null;
        }
    }

    /**
     * Distinguishes an absent UUID property (null), an explicit JSON null (Optional.empty()), and a strict UUID string
     * (Optional.of(uuid)).
     */
    public static final class NullableUuid extends ValueDeserializer<Optional<UUID>> {
        @Override
        public Optional<UUID> deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                context.handleUnexpectedToken(UUID.class, parser);
                return Optional.empty();
            }
            String value = parser.getString();
            if (!value.matches(UUID_PATTERN)) {
                context.handleWeirdStringValue(UUID.class, value, "Invalid UUID");
                return Optional.empty();
            }
            return Optional.of(UUID.fromString(value));
        }

        @Override
        public Optional<UUID> getNullValue(DeserializationContext context) {
            return Optional.empty();
        }

        @Override
        public Object getAbsentValue(DeserializationContext context) {
            return null;
        }
    }

    /** Accepts a JSON array of strings only; rejects explicit null, non-arrays, and non-string elements. */
    public static final class StrictStringList extends ValueDeserializer<List<String>> {
        @Override
        @SuppressWarnings("unchecked")
        public List<String> deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.START_ARRAY) {
                return (List<String>) context.handleUnexpectedToken(List.class, parser);
            }
            var values = new ArrayList<String>();
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (parser.currentToken() != JsonToken.VALUE_STRING) {
                    context.handleUnexpectedToken(String.class, parser);
                }
                values.add(parser.getString());
            }
            return List.copyOf(values);
        }

        @Override
        @SuppressWarnings("unchecked")
        public List<String> getNullValue(DeserializationContext context) {
            return (List<String>) context.handleUnexpectedToken(List.class, context.getParser());
        }

        @Override
        public Object getAbsentValue(DeserializationContext context) {
            return null;
        }
    }

    /** Records whether a forbidden JSON property was present with any value (including null). Absent maps to null. */
    public static final class PresentFlag extends ValueDeserializer<Boolean> {
        @Override
        public Boolean deserialize(JsonParser parser, DeserializationContext context) {
            parser.skipChildren();
            return Boolean.TRUE;
        }

        @Override
        public Boolean getNullValue(DeserializationContext context) {
            return Boolean.TRUE;
        }

        @Override
        public Object getAbsentValue(DeserializationContext context) {
            return null;
        }
    }
}
