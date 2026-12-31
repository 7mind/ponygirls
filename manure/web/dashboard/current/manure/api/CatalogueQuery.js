import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { ArtifactState_JsonCodec, ArtifactState_UEBACodec } from './ArtifactState.js';
import { CatalogueSort_JsonCodec, CatalogueSort_UEBACodec } from './CatalogueSort.js';
import { SortDirection_JsonCodec, SortDirection_UEBACodec } from './SortDirection.js';
import { Visibility_JsonCodec, Visibility_UEBACodec } from './Visibility.js';
export class CatalogueQuery {
    _query;
    _includeExpired;
    _visibility;
    _state;
    _sort;
    _direction;
    _limit;
    _cursor;
    _tags;
    _hostname;
    _projectPath;
    constructor(query, includeExpired, visibility, state, sort, direction, limit, cursor, tags, hostname, projectPath) {
        this._query = query;
        this._includeExpired = includeExpired;
        this._visibility = visibility;
        this._state = state;
        this._sort = sort;
        this._direction = direction;
        this._limit = limit;
        this._cursor = cursor;
        this._tags = tags;
        this._hostname = hostname;
        this._projectPath = projectPath;
    }
    get query() {
        return this._query;
    }
    get includeExpired() {
        return this._includeExpired;
    }
    get visibility() {
        return this._visibility;
    }
    get state() {
        return this._state;
    }
    get sort() {
        return this._sort;
    }
    get direction() {
        return this._direction;
    }
    get limit() {
        return this._limit;
    }
    get cursor() {
        return this._cursor;
    }
    get tags() {
        return this._tags;
    }
    get hostname() {
        return this._hostname;
    }
    get projectPath() {
        return this._projectPath;
    }
    toJSON() {
        return {
            query: this._query,
            includeExpired: this._includeExpired,
            visibility: this._visibility !== undefined ? this._visibility : undefined,
            state: this._state !== undefined ? this._state : undefined,
            sort: this._sort,
            direction: this._direction,
            limit: this._limit,
            cursor: this._cursor !== undefined ? this._cursor : undefined,
            tags: this._tags,
            hostname: this._hostname !== undefined ? this._hostname : undefined,
            projectPath: this._projectPath !== undefined ? this._projectPath : undefined
        };
    }
    with(overrides) {
        return new CatalogueQuery('query' in overrides ? overrides.query : this._query, 'includeExpired' in overrides ? overrides.includeExpired : this._includeExpired, 'visibility' in overrides ? overrides.visibility : this._visibility, 'state' in overrides ? overrides.state : this._state, 'sort' in overrides ? overrides.sort : this._sort, 'direction' in overrides ? overrides.direction : this._direction, 'limit' in overrides ? overrides.limit : this._limit, 'cursor' in overrides ? overrides.cursor : this._cursor, 'tags' in overrides ? overrides.tags : this._tags, 'hostname' in overrides ? overrides.hostname : this._hostname, 'projectPath' in overrides ? overrides.projectPath : this._projectPath);
    }
    static fromPlain(obj) {
        return new CatalogueQuery(obj.query, obj.includeExpired, obj.visibility, obj.state, obj.sort, obj.direction, obj.limit, obj.cursor, obj.tags, obj.hostname, obj.projectPath);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return CatalogueQuery.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return CatalogueQuery.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#CatalogueQuery';
    baboonTypeIdentifier() {
        return CatalogueQuery.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return CatalogueQuery.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return CatalogueQuery.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return CatalogueQuery.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return CatalogueQuery_JsonCodec.instance;
    }
    static binCodec() {
        return CatalogueQuery_UEBACodec.instance;
    }
}
export class CatalogueQuery_JsonCodec {
    encode(ctx, value) {
        if (this !== CatalogueQuery_JsonCodec.lazyInstance.value) {
            return CatalogueQuery_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "query": value.query,
            "includeExpired": value.includeExpired,
            "visibility": value.visibility === undefined ? null : Visibility_JsonCodec.instance.encode(BaboonCodecContext.Default, value.visibility),
            "state": value.state === undefined ? null : ArtifactState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.state),
            "sort": CatalogueSort_JsonCodec.instance.encode(BaboonCodecContext.Default, value.sort),
            "direction": SortDirection_JsonCodec.instance.encode(BaboonCodecContext.Default, value.direction),
            "limit": value.limit,
            "cursor": value.cursor === undefined ? null : value.cursor,
            "tags": Array.from(value.tags),
            "hostname": value.hostname === undefined ? null : value.hostname,
            "projectPath": value.projectPath === undefined ? null : value.projectPath,
        };
    }
    decode(ctx, json) {
        if (this !== CatalogueQuery_JsonCodec.lazyInstance.value) {
            return CatalogueQuery_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new CatalogueQuery(obj["query"], obj["includeExpired"], obj["visibility"] === undefined || obj["visibility"] === null ? undefined : obj["visibility"] === undefined || obj["visibility"] === null ? undefined : Visibility_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["visibility"]), obj["state"] === undefined || obj["state"] === null ? undefined : obj["state"] === undefined || obj["state"] === null ? undefined : ArtifactState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["state"]), CatalogueSort_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["sort"]), SortDirection_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["direction"]), BaboonJsonDecode.i32(obj["limit"]), obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"], obj["tags"].map(item => item), obj["hostname"] === undefined || obj["hostname"] === null ? undefined : obj["hostname"] === undefined || obj["hostname"] === null ? undefined : obj["hostname"], obj["projectPath"] === undefined || obj["projectPath"] === null ? undefined : obj["projectPath"] === undefined || obj["projectPath"] === null ? undefined : obj["projectPath"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return CatalogueQuery_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return CatalogueQuery_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#CatalogueQuery';
    baboonTypeIdentifier() {
        return CatalogueQuery_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new CatalogueQuery_JsonCodec());
    static get instance() {
        return CatalogueQuery_JsonCodec.lazyInstance.value;
    }
}
export class CatalogueQuery_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== CatalogueQuery_UEBACodec.lazyInstance.value) {
            CatalogueQuery_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.query);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                BinTools.writeBool(buffer, value.includeExpired);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.visibility === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    Visibility_UEBACodec.instance.encode(ctx, value.visibility, buffer);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length)))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.state === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    ArtifactState_UEBACodec.instance.encode(ctx, value.state, buffer);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length)))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                CatalogueSort_UEBACodec.instance.encode(ctx, value.sort, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                SortDirection_UEBACodec.instance.encode(ctx, value.direction, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.cursor === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.cursor);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.tags).length);
                for (const item of value.tags) {
                    BinTools.writeString(buffer, item);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.hostname === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.hostname);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.projectPath === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.projectPath);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.query);
            BinTools.writeBool(writer, value.includeExpired);
            if (value.visibility === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                Visibility_UEBACodec.instance.encode(ctx, value.visibility, writer);
            }
            if (value.state === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                ArtifactState_UEBACodec.instance.encode(ctx, value.state, writer);
            }
            CatalogueSort_UEBACodec.instance.encode(ctx, value.sort, writer);
            SortDirection_UEBACodec.instance.encode(ctx, value.direction, writer);
            BinTools.writeI32(writer, value.limit);
            if (value.cursor === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.cursor);
            }
            BinTools.writeI32(writer, Array.from(value.tags).length);
            for (const item of value.tags) {
                BinTools.writeString(writer, item);
            }
            if (value.hostname === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.hostname);
            }
            if (value.projectPath === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.projectPath);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== CatalogueQuery_UEBACodec.lazyInstance.value) {
            return CatalogueQuery_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 7);
        if (ctx.useIndices && indexCount !== 7)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = BinTools.readString(reader);
        const includeExpired = BinTools.readBool(reader);
        const visibility = (!BinTools.readBool(reader) ? undefined : Visibility_UEBACodec.instance.decode(ctx, reader));
        const state = (!BinTools.readBool(reader) ? undefined : ArtifactState_UEBACodec.instance.decode(ctx, reader));
        const sort = CatalogueSort_UEBACodec.instance.decode(ctx, reader);
        const direction = SortDirection_UEBACodec.instance.decode(ctx, reader);
        const limit = BinTools.readI32(reader);
        const cursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const tags = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const hostname = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const projectPath = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new CatalogueQuery(query, includeExpired, visibility, state, sort, direction, limit, cursor, tags, hostname, projectPath);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return CatalogueQuery_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return CatalogueQuery_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#CatalogueQuery';
    baboonTypeIdentifier() {
        return CatalogueQuery_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new CatalogueQuery_UEBACodec());
    static get instance() {
        return CatalogueQuery_UEBACodec.lazyInstance.value;
    }
}
