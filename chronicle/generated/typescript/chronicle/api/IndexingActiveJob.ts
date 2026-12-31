import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class IndexingActiveJob implements BaboonGeneratedLatest {
    private readonly _jobId: string;
    private readonly _project: string;
    private readonly _completedWindows: number;
    private readonly _totalWindows: number | undefined;
    private readonly _bulk: boolean;

    constructor(jobId: string, project: string, completedWindows: number, totalWindows: number | undefined, bulk: boolean) {
        this._jobId = jobId
        this._project = project
        this._completedWindows = completedWindows
        this._totalWindows = totalWindows
        this._bulk = bulk
    }

    public get jobId(): string {
        return this._jobId;
    }
    public get project(): string {
        return this._project;
    }
    public get completedWindows(): number {
        return this._completedWindows;
    }
    public get totalWindows(): number | undefined {
        return this._totalWindows;
    }
    public get bulk(): boolean {
        return this._bulk;
    }

    public toJSON(): Record<string, unknown> {
        return {
            jobId: this._jobId,
            project: this._project,
            completedWindows: this._completedWindows,
            totalWindows: this._totalWindows !== undefined ? this._totalWindows : undefined,
            bulk: this._bulk
        };
    }

    public with(overrides: {jobId?: string; project?: string; completedWindows?: number; totalWindows?: number | undefined; bulk?: boolean}): IndexingActiveJob {
        return new IndexingActiveJob(
            'jobId' in overrides ? overrides.jobId! : this._jobId,
            'project' in overrides ? overrides.project! : this._project,
            'completedWindows' in overrides ? overrides.completedWindows! : this._completedWindows,
            'totalWindows' in overrides ? overrides.totalWindows! : this._totalWindows,
            'bulk' in overrides ? overrides.bulk! : this._bulk
        );
    }

    public static fromPlain(obj: {jobId: string; project: string; completedWindows: number; totalWindows: number | undefined; bulk: boolean}): IndexingActiveJob {
        return new IndexingActiveJob(
            obj.jobId,
            obj.project,
            obj.completedWindows,
            obj.totalWindows,
            obj.bulk
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingActiveJob.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingActiveJob.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingActiveJob'
    public baboonTypeIdentifier() {
        return IndexingActiveJob.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return IndexingActiveJob.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return IndexingActiveJob.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return IndexingActiveJob.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexingActiveJob_JsonCodec {
        return IndexingActiveJob_JsonCodec.instance
    }
    public static binCodec(): IndexingActiveJob_UEBACodec {
        return IndexingActiveJob_UEBACodec.instance
    }
}

export class IndexingActiveJob_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexingActiveJob): unknown {
        if (this !== IndexingActiveJob_JsonCodec.lazyInstance.value) {
          return IndexingActiveJob_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "jobId": value.jobId,
            "project": value.project,
            "completedWindows": value.completedWindows,
            "totalWindows": value.totalWindows === undefined ? null : value.totalWindows,
            "bulk": value.bulk,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexingActiveJob {
        if (this !== IndexingActiveJob_JsonCodec .lazyInstance.value) {
            return IndexingActiveJob_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexingActiveJob (
            obj["jobId"] as string,
            obj["project"] as string,
            BaboonJsonDecode.i32(obj["completedWindows"]),
            obj["totalWindows"] === undefined || obj["totalWindows"] === null ? undefined : obj["totalWindows"] === undefined || obj["totalWindows"] === null ? undefined : BaboonJsonDecode.i32(obj["totalWindows"]),
            obj["bulk"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingActiveJob_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingActiveJob_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingActiveJob'
    public baboonTypeIdentifier() {
        return IndexingActiveJob_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingActiveJob_JsonCodec())
    public static get instance(): IndexingActiveJob_JsonCodec {
        return IndexingActiveJob_JsonCodec.lazyInstance.value
    }
}

export class IndexingActiveJob_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexingActiveJob, writer: BaboonBinWriter): void {
        if (this !== IndexingActiveJob_UEBACodec.lazyInstance.value) {
            IndexingActiveJob_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.jobId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.project);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.completedWindows);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.totalWindows === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.totalWindows);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.bulk);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.jobId);
            BinTools.writeString(writer, value.project);
            BinTools.writeI32(writer, value.completedWindows);
            if (value.totalWindows === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.totalWindows);
            }
            BinTools.writeBool(writer, value.bulk);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexingActiveJob {
        if (this !== IndexingActiveJob_UEBACodec .lazyInstance.value) {
            return IndexingActiveJob_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const jobId = BinTools.readUuid(reader);
        const project = BinTools.readString(reader);
        const completedWindows = BinTools.readI32(reader);
        const totalWindows = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const bulk = BinTools.readBool(reader);
        return new IndexingActiveJob(
            jobId,
            project,
            completedWindows,
            totalWindows,
            bulk,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingActiveJob_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingActiveJob_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingActiveJob'
    public baboonTypeIdentifier() {
        return IndexingActiveJob_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingActiveJob_UEBACodec())
    public static get instance(): IndexingActiveJob_UEBACodec {
        return IndexingActiveJob_UEBACodec.lazyInstance.value
    }
}