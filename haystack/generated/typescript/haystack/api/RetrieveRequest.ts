import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RetrievalMode, RetrievalMode_JsonCodec, RetrievalMode_UEBACodec} from './RetrievalMode.js'

export class RetrieveRequest implements BaboonGeneratedLatest {
    private readonly _query: string;
    private readonly _mode: RetrievalMode;
    private readonly _project: string | undefined;
    private readonly _includeArchived: boolean;
    private readonly _offset: number;
    private readonly _limit: number;

    constructor(query: string, mode: RetrievalMode, project: string | undefined, includeArchived: boolean, offset: number, limit: number) {
        this._query = query
        this._mode = mode
        this._project = project
        this._includeArchived = includeArchived
        this._offset = offset
        this._limit = limit
    }

    public get query(): string {
        return this._query;
    }
    public get mode(): RetrievalMode {
        return this._mode;
    }
    public get project(): string | undefined {
        return this._project;
    }
    public get includeArchived(): boolean {
        return this._includeArchived;
    }
    public get offset(): number {
        return this._offset;
    }
    public get limit(): number {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            query: this._query,
            mode: this._mode,
            project: this._project !== undefined ? this._project : undefined,
            includeArchived: this._includeArchived,
            offset: this._offset,
            limit: this._limit
        };
    }

    public with(overrides: {query?: string; mode?: RetrievalMode; project?: string | undefined; includeArchived?: boolean; offset?: number; limit?: number}): RetrieveRequest {
        return new RetrieveRequest(
            'query' in overrides ? overrides.query! : this._query,
            'mode' in overrides ? overrides.mode! : this._mode,
            'project' in overrides ? overrides.project! : this._project,
            'includeArchived' in overrides ? overrides.includeArchived! : this._includeArchived,
            'offset' in overrides ? overrides.offset! : this._offset,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {query: string; mode: RetrievalMode; project: string | undefined; includeArchived: boolean; offset: number; limit: number}): RetrieveRequest {
        return new RetrieveRequest(
            obj.query,
            obj.mode,
            obj.project,
            obj.includeArchived,
            obj.offset,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RetrieveRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return RetrieveRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#RetrieveRequest'
    public baboonTypeIdentifier() {
        return RetrieveRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return RetrieveRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return RetrieveRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return RetrieveRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): RetrieveRequest_JsonCodec {
        return RetrieveRequest_JsonCodec.instance
    }
    public static binCodec(): RetrieveRequest_UEBACodec {
        return RetrieveRequest_UEBACodec.instance
    }
}

export class RetrieveRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RetrieveRequest): unknown {
        if (this !== RetrieveRequest_JsonCodec.lazyInstance.value) {
          return RetrieveRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "query": value.query,
            "mode": RetrievalMode_JsonCodec.instance.encode(BaboonCodecContext.Default, value.mode),
            "project": value.project === undefined ? null : value.project,
            "includeArchived": value.includeArchived,
            "offset": value.offset,
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RetrieveRequest {
        if (this !== RetrieveRequest_JsonCodec .lazyInstance.value) {
            return RetrieveRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RetrieveRequest (
            obj["query"] as string,
            RetrievalMode_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["mode"]),
            obj["project"] === undefined || obj["project"] === null ? undefined : obj["project"] === undefined || obj["project"] === null ? undefined : obj["project"] as string,
            obj["includeArchived"] as boolean,
            BaboonJsonDecode.i32(obj["offset"]),
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RetrieveRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return RetrieveRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#RetrieveRequest'
    public baboonTypeIdentifier() {
        return RetrieveRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RetrieveRequest_JsonCodec())
    public static get instance(): RetrieveRequest_JsonCodec {
        return RetrieveRequest_JsonCodec.lazyInstance.value
    }
}

export class RetrieveRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RetrieveRequest, writer: BaboonBinWriter): void {
        if (this !== RetrieveRequest_UEBACodec.lazyInstance.value) {
            RetrieveRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.query);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                RetrievalMode_UEBACodec.instance.encode(ctx, value.mode, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.project === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.project);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.includeArchived);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.offset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.query);
            RetrievalMode_UEBACodec.instance.encode(ctx, value.mode, writer);
            if (value.project === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.project);
            }
            BinTools.writeBool(writer, value.includeArchived);
            BinTools.writeI32(writer, value.offset);
            BinTools.writeI32(writer, value.limit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RetrieveRequest {
        if (this !== RetrieveRequest_UEBACodec .lazyInstance.value) {
            return RetrieveRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = BinTools.readString(reader);
        const mode = RetrievalMode_UEBACodec.instance.decode(ctx, reader);
        const project = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const includeArchived = BinTools.readBool(reader);
        const offset = BinTools.readI32(reader);
        const limit = BinTools.readI32(reader);
        return new RetrieveRequest(
            query,
            mode,
            project,
            includeArchived,
            offset,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RetrieveRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return RetrieveRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#RetrieveRequest'
    public baboonTypeIdentifier() {
        return RetrieveRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RetrieveRequest_UEBACodec())
    public static get instance(): RetrieveRequest_UEBACodec {
        return RetrieveRequest_UEBACodec.lazyInstance.value
    }
}