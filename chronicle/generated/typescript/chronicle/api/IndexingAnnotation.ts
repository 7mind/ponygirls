import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {IndexingActiveJob, IndexingActiveJob_JsonCodec, IndexingActiveJob_UEBACodec} from './IndexingActiveJob.js'
import {IndexingProvenance, IndexingProvenance_JsonCodec, IndexingProvenance_UEBACodec} from './IndexingProvenance.js'
import {IndexingWindowBucket, IndexingWindowBucket_JsonCodec, IndexingWindowBucket_UEBACodec} from './IndexingWindowBucket.js'

export class IndexingAnnotation implements BaboonGeneratedLatest {
    private readonly _servingModel: string;
    private readonly _servingRevision: string;
    private readonly _servingPolicy: string;
    private readonly _profileIdentity: string;
    private readonly _slots: number;
    private readonly _claimOrder: string;
    private readonly _bulkLanes: number;
    private readonly _largeLanes: number;
    private readonly _provenance: Array<IndexingProvenance>;
    private readonly _windowBuckets: Array<IndexingWindowBucket>;
    private readonly _knownWindowsCompleted: bigint;
    private readonly _knownWindowsTotal: bigint;
    private readonly _activeJobs: Array<IndexingActiveJob>;

    constructor(servingModel: string, servingRevision: string, servingPolicy: string, profileIdentity: string, slots: number, claimOrder: string, bulkLanes: number, largeLanes: number, provenance: Array<IndexingProvenance>, windowBuckets: Array<IndexingWindowBucket>, knownWindowsCompleted: bigint, knownWindowsTotal: bigint, activeJobs: Array<IndexingActiveJob>) {
        this._servingModel = servingModel
        this._servingRevision = servingRevision
        this._servingPolicy = servingPolicy
        this._profileIdentity = profileIdentity
        this._slots = slots
        this._claimOrder = claimOrder
        this._bulkLanes = bulkLanes
        this._largeLanes = largeLanes
        this._provenance = provenance
        this._windowBuckets = windowBuckets
        this._knownWindowsCompleted = knownWindowsCompleted
        this._knownWindowsTotal = knownWindowsTotal
        this._activeJobs = activeJobs
    }

    public get servingModel(): string {
        return this._servingModel;
    }
    public get servingRevision(): string {
        return this._servingRevision;
    }
    public get servingPolicy(): string {
        return this._servingPolicy;
    }
    public get profileIdentity(): string {
        return this._profileIdentity;
    }
    public get slots(): number {
        return this._slots;
    }
    public get claimOrder(): string {
        return this._claimOrder;
    }
    public get bulkLanes(): number {
        return this._bulkLanes;
    }
    public get largeLanes(): number {
        return this._largeLanes;
    }
    public get provenance(): Array<IndexingProvenance> {
        return this._provenance;
    }
    public get windowBuckets(): Array<IndexingWindowBucket> {
        return this._windowBuckets;
    }
    public get knownWindowsCompleted(): bigint {
        return this._knownWindowsCompleted;
    }
    public get knownWindowsTotal(): bigint {
        return this._knownWindowsTotal;
    }
    public get activeJobs(): Array<IndexingActiveJob> {
        return this._activeJobs;
    }

    public toJSON(): Record<string, unknown> {
        return {
            servingModel: this._servingModel,
            servingRevision: this._servingRevision,
            servingPolicy: this._servingPolicy,
            profileIdentity: this._profileIdentity,
            slots: this._slots,
            claimOrder: this._claimOrder,
            bulkLanes: this._bulkLanes,
            largeLanes: this._largeLanes,
            provenance: this._provenance,
            windowBuckets: this._windowBuckets,
            knownWindowsCompleted: this._knownWindowsCompleted,
            knownWindowsTotal: this._knownWindowsTotal,
            activeJobs: this._activeJobs
        };
    }

    public with(overrides: {servingModel?: string; servingRevision?: string; servingPolicy?: string; profileIdentity?: string; slots?: number; claimOrder?: string; bulkLanes?: number; largeLanes?: number; provenance?: Array<IndexingProvenance>; windowBuckets?: Array<IndexingWindowBucket>; knownWindowsCompleted?: bigint; knownWindowsTotal?: bigint; activeJobs?: Array<IndexingActiveJob>}): IndexingAnnotation {
        return new IndexingAnnotation(
            'servingModel' in overrides ? overrides.servingModel! : this._servingModel,
            'servingRevision' in overrides ? overrides.servingRevision! : this._servingRevision,
            'servingPolicy' in overrides ? overrides.servingPolicy! : this._servingPolicy,
            'profileIdentity' in overrides ? overrides.profileIdentity! : this._profileIdentity,
            'slots' in overrides ? overrides.slots! : this._slots,
            'claimOrder' in overrides ? overrides.claimOrder! : this._claimOrder,
            'bulkLanes' in overrides ? overrides.bulkLanes! : this._bulkLanes,
            'largeLanes' in overrides ? overrides.largeLanes! : this._largeLanes,
            'provenance' in overrides ? overrides.provenance! : this._provenance,
            'windowBuckets' in overrides ? overrides.windowBuckets! : this._windowBuckets,
            'knownWindowsCompleted' in overrides ? overrides.knownWindowsCompleted! : this._knownWindowsCompleted,
            'knownWindowsTotal' in overrides ? overrides.knownWindowsTotal! : this._knownWindowsTotal,
            'activeJobs' in overrides ? overrides.activeJobs! : this._activeJobs
        );
    }

    public static fromPlain(obj: {servingModel: string; servingRevision: string; servingPolicy: string; profileIdentity: string; slots: number; claimOrder: string; bulkLanes: number; largeLanes: number; provenance: Array<IndexingProvenance>; windowBuckets: Array<IndexingWindowBucket>; knownWindowsCompleted: bigint; knownWindowsTotal: bigint; activeJobs: Array<IndexingActiveJob>}): IndexingAnnotation {
        return new IndexingAnnotation(
            obj.servingModel,
            obj.servingRevision,
            obj.servingPolicy,
            obj.profileIdentity,
            obj.slots,
            obj.claimOrder,
            obj.bulkLanes,
            obj.largeLanes,
            obj.provenance,
            obj.windowBuckets,
            obj.knownWindowsCompleted,
            obj.knownWindowsTotal,
            obj.activeJobs
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingAnnotation.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingAnnotation.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingAnnotation'
    public baboonTypeIdentifier() {
        return IndexingAnnotation.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return IndexingAnnotation.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return IndexingAnnotation.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return IndexingAnnotation.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexingAnnotation_JsonCodec {
        return IndexingAnnotation_JsonCodec.instance
    }
    public static binCodec(): IndexingAnnotation_UEBACodec {
        return IndexingAnnotation_UEBACodec.instance
    }
}

export class IndexingAnnotation_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexingAnnotation): unknown {
        if (this !== IndexingAnnotation_JsonCodec.lazyInstance.value) {
          return IndexingAnnotation_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "servingModel": value.servingModel,
            "servingRevision": value.servingRevision,
            "servingPolicy": value.servingPolicy,
            "profileIdentity": value.profileIdentity,
            "slots": value.slots,
            "claimOrder": value.claimOrder,
            "bulkLanes": value.bulkLanes,
            "largeLanes": value.largeLanes,
            "provenance": Array.from(value.provenance).map(item => IndexingProvenance_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "windowBuckets": Array.from(value.windowBuckets).map(item => IndexingWindowBucket_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "knownWindowsCompleted": value.knownWindowsCompleted.toString(),
            "knownWindowsTotal": value.knownWindowsTotal.toString(),
            "activeJobs": Array.from(value.activeJobs).map(item => IndexingActiveJob_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexingAnnotation {
        if (this !== IndexingAnnotation_JsonCodec .lazyInstance.value) {
            return IndexingAnnotation_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexingAnnotation (
            obj["servingModel"] as string,
            obj["servingRevision"] as string,
            obj["servingPolicy"] as string,
            obj["profileIdentity"] as string,
            BaboonJsonDecode.i32(obj["slots"]),
            obj["claimOrder"] as string,
            BaboonJsonDecode.i32(obj["bulkLanes"]),
            BaboonJsonDecode.i32(obj["largeLanes"]),
            (obj["provenance"] as unknown[]).map(item => IndexingProvenance_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["windowBuckets"] as unknown[]).map(item => IndexingWindowBucket_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i64(obj["knownWindowsCompleted"]),
            BaboonJsonDecode.i64(obj["knownWindowsTotal"]),
            (obj["activeJobs"] as unknown[]).map(item => IndexingActiveJob_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingAnnotation_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingAnnotation_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingAnnotation'
    public baboonTypeIdentifier() {
        return IndexingAnnotation_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingAnnotation_JsonCodec())
    public static get instance(): IndexingAnnotation_JsonCodec {
        return IndexingAnnotation_JsonCodec.lazyInstance.value
    }
}

export class IndexingAnnotation_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexingAnnotation, writer: BaboonBinWriter): void {
        if (this !== IndexingAnnotation_UEBACodec.lazyInstance.value) {
            IndexingAnnotation_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.servingModel);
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
                BinTools.writeString(buffer, value.servingRevision);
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
                BinTools.writeString(buffer, value.servingPolicy);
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
                BinTools.writeString(buffer, value.profileIdentity);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.slots);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.claimOrder);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.bulkLanes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.largeLanes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.provenance).length);
            for (const item of value.provenance) {
                IndexingProvenance_UEBACodec.instance.encode(ctx, item, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.windowBuckets).length);
            for (const item of value.windowBuckets) {
                IndexingWindowBucket_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.knownWindowsCompleted);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.knownWindowsTotal);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.activeJobs).length);
            for (const item of value.activeJobs) {
                IndexingActiveJob_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.servingModel);
            BinTools.writeString(writer, value.servingRevision);
            BinTools.writeString(writer, value.servingPolicy);
            BinTools.writeString(writer, value.profileIdentity);
            BinTools.writeI32(writer, value.slots);
            BinTools.writeString(writer, value.claimOrder);
            BinTools.writeI32(writer, value.bulkLanes);
            BinTools.writeI32(writer, value.largeLanes);
            BinTools.writeI32(writer, Array.from(value.provenance).length);
            for (const item of value.provenance) {
                IndexingProvenance_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.windowBuckets).length);
            for (const item of value.windowBuckets) {
                IndexingWindowBucket_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI64(writer, value.knownWindowsCompleted);
            BinTools.writeI64(writer, value.knownWindowsTotal);
            BinTools.writeI32(writer, Array.from(value.activeJobs).length);
            for (const item of value.activeJobs) {
                IndexingActiveJob_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexingAnnotation {
        if (this !== IndexingAnnotation_UEBACodec .lazyInstance.value) {
            return IndexingAnnotation_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 8);
        if (ctx.useIndices && indexCount !== 8) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const servingModel = BinTools.readString(reader);
        const servingRevision = BinTools.readString(reader);
        const servingPolicy = BinTools.readString(reader);
        const profileIdentity = BinTools.readString(reader);
        const slots = BinTools.readI32(reader);
        const claimOrder = BinTools.readString(reader);
        const bulkLanes = BinTools.readI32(reader);
        const largeLanes = BinTools.readI32(reader);
        const provenance = Array.from({ length: BinTools.readCount(reader) }, () => IndexingProvenance_UEBACodec.instance.decode(ctx, reader));
        const windowBuckets = Array.from({ length: BinTools.readCount(reader) }, () => IndexingWindowBucket_UEBACodec.instance.decode(ctx, reader));
        const knownWindowsCompleted = BinTools.readI64(reader);
        const knownWindowsTotal = BinTools.readI64(reader);
        const activeJobs = Array.from({ length: BinTools.readCount(reader) }, () => IndexingActiveJob_UEBACodec.instance.decode(ctx, reader));
        return new IndexingAnnotation(
            servingModel,
            servingRevision,
            servingPolicy,
            profileIdentity,
            slots,
            claimOrder,
            bulkLanes,
            largeLanes,
            provenance,
            windowBuckets,
            knownWindowsCompleted,
            knownWindowsTotal,
            activeJobs,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingAnnotation_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingAnnotation_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingAnnotation'
    public baboonTypeIdentifier() {
        return IndexingAnnotation_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingAnnotation_UEBACodec())
    public static get instance(): IndexingAnnotation_UEBACodec {
        return IndexingAnnotation_UEBACodec.lazyInstance.value
    }
}