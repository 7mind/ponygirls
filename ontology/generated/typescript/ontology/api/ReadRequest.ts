import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ReadView, ReadView_JsonCodec, ReadView_UEBACodec} from './ReadView.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'

export class ReadRequest implements BaboonGeneratedLatest {
    private readonly _scope: string;
    private readonly _view: ReadView;
    private readonly _targets: Array<Ref>;
    private readonly _cursor: string | undefined;
    private readonly _limit: number;

    constructor(scope: string, view: ReadView, targets: Array<Ref>, cursor: string | undefined, limit: number) {
        this._scope = scope
        this._view = view
        this._targets = targets
        this._cursor = cursor
        this._limit = limit
    }

    public get scope(): string {
        return this._scope;
    }
    public get view(): ReadView {
        return this._view;
    }
    public get targets(): Array<Ref> {
        return this._targets;
    }
    public get cursor(): string | undefined {
        return this._cursor;
    }
    public get limit(): number {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            scope: this._scope,
            view: this._view,
            targets: this._targets,
            cursor: this._cursor !== undefined ? this._cursor : undefined,
            limit: this._limit
        };
    }

    public with(overrides: {scope?: string; view?: ReadView; targets?: Array<Ref>; cursor?: string | undefined; limit?: number}): ReadRequest {
        return new ReadRequest(
            'scope' in overrides ? overrides.scope! : this._scope,
            'view' in overrides ? overrides.view! : this._view,
            'targets' in overrides ? overrides.targets! : this._targets,
            'cursor' in overrides ? overrides.cursor! : this._cursor,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {scope: string; view: ReadView; targets: Array<Ref>; cursor: string | undefined; limit: number}): ReadRequest {
        return new ReadRequest(
            obj.scope,
            obj.view,
            obj.targets,
            obj.cursor,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ReadRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ReadRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ReadRequest'
    public baboonTypeIdentifier() {
        return ReadRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ReadRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ReadRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ReadRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): ReadRequest_JsonCodec {
        return ReadRequest_JsonCodec.instance
    }
    public static binCodec(): ReadRequest_UEBACodec {
        return ReadRequest_UEBACodec.instance
    }
}

export class ReadRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ReadRequest): unknown {
        if (this !== ReadRequest_JsonCodec.lazyInstance.value) {
          return ReadRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "scope": value.scope,
            "view": ReadView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
            "targets": Array.from(value.targets).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "cursor": value.cursor === undefined ? null : value.cursor,
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ReadRequest {
        if (this !== ReadRequest_JsonCodec .lazyInstance.value) {
            return ReadRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ReadRequest (
            obj["scope"] as string,
            ReadView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
            (obj["targets"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] as string,
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ReadRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ReadRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ReadRequest'
    public baboonTypeIdentifier() {
        return ReadRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ReadRequest_JsonCodec())
    public static get instance(): ReadRequest_JsonCodec {
        return ReadRequest_JsonCodec.lazyInstance.value
    }
}

export class ReadRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ReadRequest, writer: BaboonBinWriter): void {
        if (this !== ReadRequest_UEBACodec.lazyInstance.value) {
            ReadRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.scope);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                ReadView_UEBACodec.instance.encode(ctx, value.view, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.targets).length);
            for (const item of value.targets) {
                Ref_UEBACodec.instance.encode(ctx, item, buffer);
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
                if (value.cursor === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.cursor);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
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
            BinTools.writeString(writer, value.scope);
            ReadView_UEBACodec.instance.encode(ctx, value.view, writer);
            BinTools.writeI32(writer, Array.from(value.targets).length);
            for (const item of value.targets) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.cursor === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.cursor);
            }
            BinTools.writeI32(writer, value.limit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ReadRequest {
        if (this !== ReadRequest_UEBACodec .lazyInstance.value) {
            return ReadRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const scope = BinTools.readString(reader);
        const view = ReadView_UEBACodec.instance.decode(ctx, reader);
        const targets = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        const cursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const limit = BinTools.readI32(reader);
        return new ReadRequest(
            scope,
            view,
            targets,
            cursor,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ReadRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ReadRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ReadRequest'
    public baboonTypeIdentifier() {
        return ReadRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ReadRequest_UEBACodec())
    public static get instance(): ReadRequest_UEBACodec {
        return ReadRequest_UEBACodec.lazyInstance.value
    }
}