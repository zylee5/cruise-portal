package com.cruiseportal.dining;

import java.util.Optional;
import java.util.UUID;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

/**
 * Strict Jackson deserializers shared by dining MVC request records.
 * Public within the dining module only.
 */
public final class DiningJson {
    public static final String UUID_PATTERN = "[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";

    private DiningJson() {}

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

    /** Accepts a JSON string or explicit JSON null; rejects non-string tokens. Absent maps to null. */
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

    /** Returns a JSON string when present, or null for any non-string token (used for opaque card scans). */
    public static final class LenientString extends ValueDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() == JsonToken.VALUE_STRING) {
                return parser.getString();
            }
            parser.skipChildren();
            return null;
        }

        @Override
        public String getNullValue(DeserializationContext context) {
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

    /**
     * Distinguishes an absent property (null), an explicit JSON null (Optional.empty()), and a JSON integer
     * (Optional.of(value)); rejects non-integer tokens.
     */
    public static final class PresentLong extends ValueDeserializer<Optional<Long>> {
        @Override
        public Optional<Long> deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT) {
                context.handleUnexpectedToken(Long.class, parser);
                return Optional.empty();
            }
            return Optional.of(parser.getLongValue());
        }

        @Override
        public Optional<Long> getNullValue(DeserializationContext context) {
            return Optional.empty();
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
}
