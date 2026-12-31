import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Completion, Completion_JsonCodec, Completion_UEBACodec} from './Completion.js'
import {ContentView, ContentView_JsonCodec, ContentView_UEBACodec} from './ContentView.js'
import {Metadata, Metadata_JsonCodec, Metadata_UEBACodec} from './Metadata.js'
import {SourceIdentity, SourceIdentity_JsonCodec, SourceIdentity_UEBACodec} from './SourceIdentity.js'

export class SessionInfo implements BaboonGeneratedLatest {
    private readonly _view: ContentView;
    private readonly _id: string;
    private readonly _ownerId: string;
    private readonly _revision: number;
    private readonly _indexedRevision: number | undefined;
    private readonly _metadata: Metadata;
    private readonly _source: SourceIdentity;
    private readonly _completion: Completion;
    private readonly _redacted: boolean;

    constructor(view: ContentView, id: string, ownerId: string, revision: number, indexedRevision: number | undefined, metadata: Metadata, source: SourceIdentity, completion: Completion, redacted: boolean) {
        this._view = view
        this._id = id
        this._ownerId = ownerId
        this._revision = revision
        this._indexedRevision = indexedRevision
        this._metadata = metadata
        this._source = source
        this._completion = completion
        this._redacted = redacted
    }

    public get view(): ContentView {
        return this._view;
    }
    public get id(): string {
        return this._id;
    }
    public get ownerId(): string {
        return this._ownerId;
    }
    public get revision(): number {
        return this._revision;
    }
    public get indexedRevision(): number | undefined {
        return this._indexedRevision;
    }
    public get metadata(): Metadata {
        return this._metadata;
    }
    public get source(): SourceIdentity {
        return this._source;
    }
    public get completion(): Completion {
        return this._completion;
    }
    public get redacted(): boolean {
        return this._redacted;
    }

    public toJSON(): Record<string, unknown> {
        return {
            view: this._view,
            id: this._id,
            ownerId: this._ownerId,
            revision: this._revision,
            indexedRevision: this._indexedRevision !== undefined ? this._indexedRevision : undefined,
            metadata: this._metadata,
            source: this._source,
            completion: this._completion,
            redacted: this._redacted
        };
    }

    public with(overrides: {view?: ContentView; id?: string; ownerId?: string; revision?: number; indexedRevision?: number | undefined; metadata?: Metadata; source?: SourceIdentity; completion?: Completion; redacted?: boolean}): SessionInfo {
        return new SessionInfo(
            'view' in overrides ? overrides.view! : this._view,
            'id' in overrides ? overrides.id! : this._id,
            'ownerId' in overrides ? overrides.ownerId! : this._ownerId,
            'revision' in overrides ? overrides.revision! : this._revision,
            'indexedRevision' in overrides ? overrides.indexedRevision! : this._indexedRevision,
            'metadata' in overrides ? overrides.metadata! : this._metadata,
            'source' in overrides ? overrides.source! : this._source,
            'completion' in overrides ? overrides.completion! : this._completion,
            'redacted' in overrides ? overrides.redacted! : this._redacted
        );
    }

    public static fromPlain(obj: {view: ContentView; id: string; ownerId: string; revision: number; indexedRevision: number | undefined; metadata: Metadata; source: SourceIdentity; completion: Completion; redacted: boolean}): SessionInfo {
        return new SessionInfo(
            obj.view,
            obj.id,
            obj.ownerId,
            obj.revision,
            obj.indexedRevision,
            obj.metadata,
            obj.source,
            obj.completion,
            obj.redacted
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SessionInfo.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SessionInfo.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SessionInfo'
    public baboonTypeIdentifier() {
        return SessionInfo.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return SessionInfo.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return SessionInfo.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return SessionInfo.BaboonMinReaderVersions
    }
    public static jsonCodec(): SessionInfo_JsonCodec {
        return SessionInfo_JsonCodec.instance
    }
    public static binCodec(): SessionInfo_UEBACodec {
        return SessionInfo_UEBACodec.instance
    }
}

export class SessionInfo_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SessionInfo): unknown {
        if (this !== SessionInfo_JsonCodec.lazyInstance.value) {
          return SessionInfo_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "view": ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
            "id": value.id,
            "ownerId": value.ownerId,
            "revision": value.revision,
            "indexedRevision": value.indexedRevision === undefined ? null : value.indexedRevision,
            "metadata": Metadata_JsonCodec.instance.encode(BaboonCodecContext.Default, value.metadata),
            "source": SourceIdentity_JsonCodec.instance.encode(BaboonCodecContext.Default, value.source),
            "completion": Completion_JsonCodec.instance.encode(BaboonCodecContext.Default, value.completion),
            "redacted": value.redacted,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SessionInfo {
        if (this !== SessionInfo_JsonCodec .lazyInstance.value) {
            return SessionInfo_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SessionInfo (
            ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
            obj["id"] as string,
            obj["ownerId"] as string,
            BaboonJsonDecode.i32(obj["revision"]),
            obj["indexedRevision"] === undefined || obj["indexedRevision"] === null ? undefined : obj["indexedRevision"] === undefined || obj["indexedRevision"] === null ? undefined : BaboonJsonDecode.i32(obj["indexedRevision"]),
            Metadata_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["metadata"]),
            SourceIdentity_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["source"]),
            Completion_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["completion"]),
            obj["redacted"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SessionInfo_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SessionInfo_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SessionInfo'
    public baboonTypeIdentifier() {
        return SessionInfo_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SessionInfo_JsonCodec())
    public static get instance(): SessionInfo_JsonCodec {
        return SessionInfo_JsonCodec.lazyInstance.value
    }
}

export class SessionInfo_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SessionInfo, writer: BaboonBinWriter): void {
        if (this !== SessionInfo_UEBACodec.lazyInstance.value) {
            SessionInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ContentView_UEBACodec.instance.encode(ctx, value.view, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.id);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.ownerId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.revision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.indexedRevision === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.indexedRevision);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Metadata_UEBACodec.instance.encode(ctx, value.metadata, buffer);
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
                SourceIdentity_UEBACodec.instance.encode(ctx, value.source, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Completion_UEBACodec.instance.encode(ctx, value.completion, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.redacted);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
            BinTools.writeUuid(writer, value.id);
            BinTools.writeString(writer, value.ownerId);
            BinTools.writeI32(writer, value.revision);
            if (value.indexedRevision === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.indexedRevision);
            }
            Metadata_UEBACodec.instance.encode(ctx, value.metadata, writer);
            SourceIdentity_UEBACodec.instance.encode(ctx, value.source, writer);
            Completion_UEBACodec.instance.encode(ctx, value.completion, writer);
            BinTools.writeBool(writer, value.redacted);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SessionInfo {
        if (this !== SessionInfo_UEBACodec .lazyInstance.value) {
            return SessionInfo_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const view = ContentView_UEBACodec.instance.decode(ctx, reader);
        const id = BinTools.readUuid(reader);
        const ownerId = BinTools.readString(reader);
        const revision = BinTools.readI32(reader);
        const indexedRevision = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const metadata = Metadata_UEBACodec.instance.decode(ctx, reader);
        const source = SourceIdentity_UEBACodec.instance.decode(ctx, reader);
        const completion = Completion_UEBACodec.instance.decode(ctx, reader);
        const redacted = BinTools.readBool(reader);
        return new SessionInfo(
            view,
            id,
            ownerId,
            revision,
            indexedRevision,
            metadata,
            source,
            completion,
            redacted,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SessionInfo_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SessionInfo_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SessionInfo'
    public baboonTypeIdentifier() {
        return SessionInfo_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SessionInfo_UEBACodec())
    public static get instance(): SessionInfo_UEBACodec {
        return SessionInfo_UEBACodec.lazyInstance.value
    }
}