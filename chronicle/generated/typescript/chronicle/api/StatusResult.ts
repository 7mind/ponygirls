import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {JobInfo, JobInfo_JsonCodec, JobInfo_UEBACodec} from './JobInfo.js'

export class StatusResult implements BaboonGeneratedLatest {
    private readonly _jobs: Array<JobInfo>;
    private readonly _total: number;

    constructor(jobs: Array<JobInfo>, total: number) {
        this._jobs = jobs
        this._total = total
    }

    public get jobs(): Array<JobInfo> {
        return this._jobs;
    }
    public get total(): number {
        return this._total;
    }

    public toJSON(): Record<string, unknown> {
        return {
            jobs: this._jobs,
            total: this._total
        };
    }

    public with(overrides: {jobs?: Array<JobInfo>; total?: number}): StatusResult {
        return new StatusResult(
            'jobs' in overrides ? overrides.jobs! : this._jobs,
            'total' in overrides ? overrides.total! : this._total
        );
    }

    public static fromPlain(obj: {jobs: Array<JobInfo>; total: number}): StatusResult {
        return new StatusResult(
            obj.jobs,
            obj.total
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return StatusResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return StatusResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#StatusResult'
    public baboonTypeIdentifier() {
        return StatusResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return StatusResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return StatusResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return StatusResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): StatusResult_JsonCodec {
        return StatusResult_JsonCodec.instance
    }
    public static binCodec(): StatusResult_UEBACodec {
        return StatusResult_UEBACodec.instance
    }
}

export class StatusResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: StatusResult): unknown {
        if (this !== StatusResult_JsonCodec.lazyInstance.value) {
          return StatusResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "jobs": Array.from(value.jobs).map(item => JobInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "total": value.total,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): StatusResult {
        if (this !== StatusResult_JsonCodec .lazyInstance.value) {
            return StatusResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new StatusResult (
            (obj["jobs"] as unknown[]).map(item => JobInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i32(obj["total"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return StatusResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return StatusResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#StatusResult'
    public baboonTypeIdentifier() {
        return StatusResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new StatusResult_JsonCodec())
    public static get instance(): StatusResult_JsonCodec {
        return StatusResult_JsonCodec.lazyInstance.value
    }
}

export class StatusResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: StatusResult, writer: BaboonBinWriter): void {
        if (this !== StatusResult_UEBACodec.lazyInstance.value) {
            StatusResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.jobs).length);
            for (const item of value.jobs) {
                JobInfo_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.total);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.jobs).length);
            for (const item of value.jobs) {
                JobInfo_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, value.total);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): StatusResult {
        if (this !== StatusResult_UEBACodec .lazyInstance.value) {
            return StatusResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const jobs = Array.from({ length: BinTools.readCount(reader) }, () => JobInfo_UEBACodec.instance.decode(ctx, reader));
        const total = BinTools.readI32(reader);
        return new StatusResult(
            jobs,
            total,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return StatusResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return StatusResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#StatusResult'
    public baboonTypeIdentifier() {
        return StatusResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new StatusResult_UEBACodec())
    public static get instance(): StatusResult_UEBACodec {
        return StatusResult_UEBACodec.lazyInstance.value
    }
}