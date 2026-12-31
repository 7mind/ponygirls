import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {SearchMode, SearchMode_JsonCodec, SearchMode_UEBACodec} from './SearchMode.js'

export class SearchRequest implements BaboonGeneratedLatest {
    private readonly _query: string;
    private readonly _mode: SearchMode;
    private readonly _room: string | undefined;
    private readonly _direct: boolean | undefined;
    private readonly _sender: string | undefined;
    private readonly _includeArchived: boolean;
    private readonly _othersDirect: boolean;
    private readonly _offset: number;
    private readonly _limit: number;

    constructor(query: string, mode: SearchMode, room: string | undefined, direct: boolean | undefined, sender: string | undefined, includeArchived: boolean, othersDirect: boolean, offset: number, limit: number) {
        this._query = query
        this._mode = mode
        this._room = room
        this._direct = direct
        this._sender = sender
        this._includeArchived = includeArchived
        this._othersDirect = othersDirect
        this._offset = offset
        this._limit = limit
    }

    public get query(): string {
        return this._query;
    }
    public get mode(): SearchMode {
        return this._mode;
    }
    public get room(): string | undefined {
        return this._room;
    }
    public get direct(): boolean | undefined {
        return this._direct;
    }
    public get sender(): string | undefined {
        return this._sender;
    }
    public get includeArchived(): boolean {
        return this._includeArchived;
    }
    public get othersDirect(): boolean {
        return this._othersDirect;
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
            room: this._room !== undefined ? this._room : undefined,
            direct: this._direct !== undefined ? this._direct : undefined,
            sender: this._sender !== undefined ? this._sender : undefined,
            includeArchived: this._includeArchived,
            othersDirect: this._othersDirect,
            offset: this._offset,
            limit: this._limit
        };
    }

    public with(overrides: {query?: string; mode?: SearchMode; room?: string | undefined; direct?: boolean | undefined; sender?: string | undefined; includeArchived?: boolean; othersDirect?: boolean; offset?: number; limit?: number}): SearchRequest {
        return new SearchRequest(
            'query' in overrides ? overrides.query! : this._query,
            'mode' in overrides ? overrides.mode! : this._mode,
            'room' in overrides ? overrides.room! : this._room,
            'direct' in overrides ? overrides.direct! : this._direct,
            'sender' in overrides ? overrides.sender! : this._sender,
            'includeArchived' in overrides ? overrides.includeArchived! : this._includeArchived,
            'othersDirect' in overrides ? overrides.othersDirect! : this._othersDirect,
            'offset' in overrides ? overrides.offset! : this._offset,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {query: string; mode: SearchMode; room: string | undefined; direct: boolean | undefined; sender: string | undefined; includeArchived: boolean; othersDirect: boolean; offset: number; limit: number}): SearchRequest {
        return new SearchRequest(
            obj.query,
            obj.mode,
            obj.room,
            obj.direct,
            obj.sender,
            obj.includeArchived,
            obj.othersDirect,
            obj.offset,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchRequest'
    public baboonTypeIdentifier() {
        return SearchRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return SearchRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return SearchRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return SearchRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchRequest_JsonCodec {
        return SearchRequest_JsonCodec.instance
    }
    public static binCodec(): SearchRequest_UEBACodec {
        return SearchRequest_UEBACodec.instance
    }
}

export class SearchRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchRequest): unknown {
        if (this !== SearchRequest_JsonCodec.lazyInstance.value) {
          return SearchRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "query": value.query,
            "mode": SearchMode_JsonCodec.instance.encode(BaboonCodecContext.Default, value.mode),
            "room": value.room === undefined ? null : value.room,
            "direct": value.direct === undefined ? null : value.direct,
            "sender": value.sender === undefined ? null : value.sender,
            "includeArchived": value.includeArchived,
            "othersDirect": value.othersDirect,
            "offset": value.offset,
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchRequest {
        if (this !== SearchRequest_JsonCodec .lazyInstance.value) {
            return SearchRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchRequest (
            obj["query"] as string,
            SearchMode_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["mode"]),
            obj["room"] === undefined || obj["room"] === null ? undefined : obj["room"] === undefined || obj["room"] === null ? undefined : obj["room"] as string,
            obj["direct"] === undefined || obj["direct"] === null ? undefined : obj["direct"] === undefined || obj["direct"] === null ? undefined : obj["direct"] as boolean,
            obj["sender"] === undefined || obj["sender"] === null ? undefined : obj["sender"] === undefined || obj["sender"] === null ? undefined : obj["sender"] as string,
            obj["includeArchived"] as boolean,
            obj["othersDirect"] as boolean,
            BaboonJsonDecode.i32(obj["offset"]),
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchRequest'
    public baboonTypeIdentifier() {
        return SearchRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchRequest_JsonCodec())
    public static get instance(): SearchRequest_JsonCodec {
        return SearchRequest_JsonCodec.lazyInstance.value
    }
}

export class SearchRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SearchRequest, writer: BaboonBinWriter): void {
        if (this !== SearchRequest_UEBACodec.lazyInstance.value) {
            SearchRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                SearchMode_UEBACodec.instance.encode(ctx, value.mode, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.room === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.room);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.direct === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeBool(buffer, value.direct);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.sender === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.sender);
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
                
                BinTools.writeBool(buffer, value.othersDirect);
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
            SearchMode_UEBACodec.instance.encode(ctx, value.mode, writer);
            if (value.room === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.room);
            }
            if (value.direct === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeBool(writer, value.direct);
            }
            if (value.sender === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.sender);
            }
            BinTools.writeBool(writer, value.includeArchived);
            BinTools.writeBool(writer, value.othersDirect);
            BinTools.writeI32(writer, value.offset);
            BinTools.writeI32(writer, value.limit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SearchRequest {
        if (this !== SearchRequest_UEBACodec .lazyInstance.value) {
            return SearchRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = BinTools.readString(reader);
        const mode = SearchMode_UEBACodec.instance.decode(ctx, reader);
        const room = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const direct = (!BinTools.readBool(reader) ? undefined : BinTools.readBool(reader));
        const sender = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const includeArchived = BinTools.readBool(reader);
        const othersDirect = BinTools.readBool(reader);
        const offset = BinTools.readI32(reader);
        const limit = BinTools.readI32(reader);
        return new SearchRequest(
            query,
            mode,
            room,
            direct,
            sender,
            includeArchived,
            othersDirect,
            offset,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchRequest'
    public baboonTypeIdentifier() {
        return SearchRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchRequest_UEBACodec())
    public static get instance(): SearchRequest_UEBACodec {
        return SearchRequest_UEBACodec.lazyInstance.value
    }
}