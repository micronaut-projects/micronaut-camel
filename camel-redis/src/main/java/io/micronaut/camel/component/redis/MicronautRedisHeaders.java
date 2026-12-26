/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.camel.component.redis;

import org.apache.camel.spi.Metadata;

/**
 * The message headers of the {@code micronaut-redis} component, which hold the arguments of the commands.
 * They have the names of those of Camel's {@code spring-redis} component.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
public final class MicronautRedisHeaders {

    /** The key, unless the endpoint has the {@code key} option. */
    @Metadata(label = "producer", javaType = "String")
    public static final String KEY = "CamelRedis.Key";
    /** The keys of a command with several. */
    @Metadata(label = "producer", javaType = "Collection<String>")
    public static final String KEYS = "CamelRedis.Keys";
    /** The field of a hash. */
    @Metadata(label = "producer", javaType = "String")
    public static final String FIELD = "CamelRedis.Field";
    /** The fields of a hash. */
    @Metadata(label = "producer", javaType = "Collection<String>")
    public static final String FIELDS = "CamelRedis.Fields";
    /** The value, by default the message body. */
    @Metadata(label = "producer", javaType = "Object")
    public static final String VALUE = "CamelRedis.Value";
    /** The values of a command with several, by key, by field, or as a collection. */
    @Metadata(label = "producer", javaType = "Map<String, Object> or Collection<Object>")
    public static final String VALUES = "CamelRedis.Values";
    /** The start of a range. */
    @Metadata(label = "producer", javaType = "Long")
    public static final String START = "CamelRedis.Start";
    /** The end of a range, which includes it. */
    @Metadata(label = "producer", javaType = "Long")
    public static final String END = "CamelRedis.End";
    /** The time to live of a key, or how long a command waits for a value. */
    @Metadata(label = "producer", javaType = "Long")
    public static final String TIMEOUT = "CamelRedis.Timeout";
    /** The offset in a value. */
    @Metadata(label = "producer", javaType = "Long")
    public static final String OFFSET = "CamelRedis.Offset";
    /** The key that receives the result. */
    @Metadata(label = "producer", javaType = "String")
    public static final String DESTINATION = "CamelRedis.Destination";
    /** The channel of a message that is received, or to publish to, unless the endpoint has the {@code channels} option. */
    @Metadata(label = "common", javaType = "String")
    public static final String CHANNEL = "CamelRedis.Channel";
    /** The message to publish, by default the message body. */
    @Metadata(label = "producer", javaType = "Object")
    public static final String MESSAGE = "CamelRedis.Message";
    /** The index of an element of a list. */
    @Metadata(label = "producer", javaType = "Long")
    public static final String INDEX = "CamelRedis.Index";
    /** Where to insert an element of a list: {@code BEFORE} or {@code AFTER} the pivot. */
    @Metadata(label = "producer", javaType = "String")
    public static final String POSITION = "CamelRedis.Position";
    /** The element of a list next to which another is inserted. */
    @Metadata(label = "producer", javaType = "String")
    public static final String PIVOT = "CamelRedis.Pivot";
    /** How many elements to remove or to return. */
    @Metadata(label = "producer", javaType = "Long")
    public static final String COUNT = "CamelRedis.Count";
    /** The Unix time at which a key expires. */
    @Metadata(label = "producer", javaType = "Long")
    public static final String TIMESTAMP = "CamelRedis.Timestamp";
    /** The pattern that matched the channel of a message that is received, or of the keys to find. */
    @Metadata(label = "common", javaType = "String")
    public static final String PATTERN = "CamelRedis.Pattern";
    /** The index of a database. */
    @Metadata(label = "producer", javaType = "Integer")
    public static final String DB = "CamelRedis.Db";
    /** The score of an element of a sorted set. */
    @Metadata(label = "producer", javaType = "Double")
    public static final String SCORE = "CamelRedis.Score";
    /** The lowest score. */
    @Metadata(label = "producer", javaType = "Double")
    public static final String MIN = "CamelRedis.Min";
    /** The highest score. */
    @Metadata(label = "producer", javaType = "Double")
    public static final String MAX = "CamelRedis.Max";
    /** What to add to a score. */
    @Metadata(label = "producer", javaType = "Double")
    public static final String INCREMENT = "CamelRedis.Increment";
    /** Whether the elements of a sorted set are returned with their scores. */
    @Metadata(label = "producer", javaType = "Boolean")
    public static final String WITHSCORE = "CamelRedis.WithScore";
    /** The latitude of a place. */
    @Metadata(label = "producer", javaType = "Double")
    public static final String LATITUDE = "CamelRedis.Latitude";
    /** The longitude of a place. */
    @Metadata(label = "producer", javaType = "Double")
    public static final String LONGITUDE = "CamelRedis.Longitude";
    /** The radius around a place, in meters. */
    @Metadata(label = "producer", javaType = "Double")
    public static final String RADIUS = "CamelRedis.Radius";

    private MicronautRedisHeaders() {
    }
}
